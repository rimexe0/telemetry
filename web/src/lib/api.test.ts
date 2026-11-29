import { afterEach, expect, test, vi } from 'vitest';
import { answerSession, getEarnPlan, getEarnToday, listTasks, saveEarnPlan, setTaskDone, startSession, stopSession, updateTask, APIError, clearCache, getBudget, getReasons, listHabits, onFresh, panelSession, saveReasons, updateHabit, getCurrentAlignment, getCurrentAttendedExecutionSession, getCurrentPrimaryExecutionSession, getExecutionSummary, iterateObservationHistory, listExecutionInterleaves, listObservations, returnToPrimary, setClerkTokenProvider, startExecutionSession, startPanelSession } from './api';
import type { Observation } from './api';

afterEach(() => {
  clearCache();
  setClerkTokenProvider(undefined);
  vi.unstubAllGlobals();
});

test('observation queries remain bounded, time-scoped and same-origin', async () => {
  const fetch = vi.fn().mockResolvedValue(
    new Response(JSON.stringify({ observations: [] }), { status: 200, headers: { 'Content-Type': 'application/json' } })
  );
  vi.stubGlobal('fetch', fetch);

  await listObservations({
    sourceInstanceKey: 'activitywatch:mac:codex',
    from: new Date('2026-09-07T00:00:00Z'),
    to: new Date('2026-09-08T00:00:00Z')
  });

  expect(fetch).toHaveBeenCalledWith(
    '/v1/observations?from=2026-09-07T00%3A00%3A00.000Z&to=2026-09-08T00%3A00%3A00.000Z&limit=1000&source_instance_key=activitywatch%3Amac%3Acodex',
    expect.objectContaining({ credentials: 'same-origin' })
  );
});

test('panel login sends the owner token only to the same-origin session endpoint', async () => {
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ authenticated: true }), { status: 200 }));
  vi.stubGlobal('fetch', fetch);

  await startPanelSession('panel-token');

  expect(fetch).toHaveBeenCalledWith(
    '/v1/panel/session',
    expect.objectContaining({ method: 'POST', body: '{"token":"panel-token"}', credentials: 'same-origin' })
  );
});

test('Clerk session tokens are attached in memory to owner API requests', async () => {
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ authenticated: true }), { status: 200 }));
  vi.stubGlobal('fetch', fetch);
  setClerkTokenProvider(async () => 'clerk-session-token');

  await startPanelSession('legacy-token');

  const request = fetch.mock.calls[0][1] as RequestInit;
  expect(new Headers(request.headers).get('Authorization')).toBe('Bearer clerk-session-token');
  expect(request.body).toBe('{"token":"legacy-token"}');
});

test('API errors preserve the server message without returning a token', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(new Response(JSON.stringify({ error: { detail: 'valid panel credentials are required' } }), { status: 401 }))
  );

  await expect(startPanelSession('wrong')).rejects.toEqual(new APIError(401, 'valid panel credentials are required'));
});

test('saturated health windows are split into adjacent half-open ranges', async () => {
  const {loadHealthHistory} = await import('./api');
  const fetch = vi.fn().mockImplementation((path:string) => {
    const url = new URL(path,'http://localhost');
    const from=Date.parse(url.searchParams.get('from')!); const to=Date.parse(url.searchParams.get('to')!);
    const observations = to-from > 2 ? Array(1000).fill({}) : [{source_record_key:String(from)}];
    return Promise.resolve(new Response(JSON.stringify({observations}),{status:200}));
  });
  vi.stubGlobal('fetch',fetch);
  expect(await loadHealthHistory('health',new Date(0),new Date(4))).toEqual([{source_record_key:'0'},{source_record_key:'2'}]);
  expect(fetch).toHaveBeenCalledTimes(3);
});

test('observation history yields each complete slice before fetching the next slice', async () => {
  const response = (observations: unknown[]) => new Response(JSON.stringify({ observations }), { status: 200 });
  const fetch = vi.fn()
    .mockResolvedValueOnce(response(Array(1000).fill({ source_record_key: 'capped' })))
    .mockResolvedValueOnce(response([{ source_record_key: 'left' }]))
    .mockResolvedValueOnce(response([{ source_record_key: 'right' }]));
  vi.stubGlobal('fetch', fetch);

  const history = iterateObservationHistory('aw-window', new Date(0), new Date(4));
  const first = await history.next();
  expect(first.value?.map((row: Observation) => row.source_record_key)).toEqual(['left']);
  expect(fetch).toHaveBeenCalledTimes(2);

  const second = await history.next();
  expect(second.value?.map((row: Observation) => row.source_record_key)).toEqual(['right']);
  expect(fetch).toHaveBeenCalledTimes(3);
  expect((await history.next()).done).toBe(true);
});

test('an unsplittable saturated health window fails instead of returning partial totals',async()=>{
  const {loadHealthHistory}=await import('./api');
  vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response(JSON.stringify({observations:Array(1000).fill({})}),{status:200})));
  await expect(loadHealthHistory('health',new Date(0),new Date(1))).rejects.toThrow('paginated API');
});

test('collection health stays bounded, same-origin and cancellable', async () => {
  const { collectionHealth } = await import('./api');
  const result = { checked_at: '2026-09-12T10:00:00Z', sources: [], sources_truncated: false, devices: [] };
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify(result), { status: 200 }));
  vi.stubGlobal('fetch', fetch);
  const controller = new AbortController();
  expect(await collectionHealth(controller.signal)).toEqual(result);
  expect(fetch).toHaveBeenCalledWith('/v1/collection/health?limit=100&samples=24',
    expect.objectContaining({ credentials: 'same-origin', signal: controller.signal }));
});

test('current alignment stays owner-scoped and carries an explicit evaluation time', async () => {
  const alignment = { alignment_state: 'unknown', reason_code: 'missing_evidence', evidence: [] };
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ alignment }), { status: 200 }));
  vi.stubGlobal('fetch', fetch);

  await getCurrentAlignment(new Date('2026-09-23T10:15:00Z'));

  expect(fetch).toHaveBeenCalledWith(
    '/v1/alignment/current?at=2026-09-23T10%3A15%3A00.000Z',
    expect.objectContaining({ credentials: 'same-origin' })
  );
});

test('execution summary stays owner-scoped and requests only the selected bounded window', async () => {
  const summary = { possible_unplanned_switch_count: 1, possible_unplanned_switches: [], metric_sources: [], metric_sources_truncated: false };
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ summary }), { status: 200 }));
  vi.stubGlobal('fetch', fetch);

  expect(await getExecutionSummary(new Date('2026-09-23T00:00:00Z'), new Date('2026-09-23T21:00:00Z'))).toEqual(summary);
  expect(fetch).toHaveBeenCalledWith(
    '/v1/execution/summary?from=2026-09-23T00%3A00%3A00.000Z&to=2026-09-23T21%3A00%3A00.000Z',
    expect.objectContaining({ credentials: 'same-origin' })
  );
});

test('primary and attended execution reads remain distinct and interleaves bounded', async () => {
  const primary = { id: 7, role: 'primary', state: 'waiting_external' };
  const attended = { id: 8, role: 'waiting_interleave', primary_session_id: 7, state: 'active' };
  const fetch = vi.fn()
    .mockResolvedValueOnce(new Response(JSON.stringify({ session: primary }), { status: 200 }))
    .mockResolvedValueOnce(new Response(JSON.stringify({ session: attended }), { status: 200 }))
    .mockResolvedValueOnce(new Response(JSON.stringify({ sessions: [attended] }), { status: 200 }));
  vi.stubGlobal('fetch', fetch);

  expect(await getCurrentPrimaryExecutionSession()).toEqual(primary);
  expect(await getCurrentAttendedExecutionSession()).toEqual(attended);
  expect(await listExecutionInterleaves(7, 9)).toEqual([attended]);
  expect(fetch.mock.calls.map(([url]) => url)).toEqual([
    '/v1/execution/primary',
    '/v1/execution/attended',
    '/v1/execution/sessions/7/interleaves?limit=9'
  ]);
  for (const [, options] of fetch.mock.calls) expect(options.credentials).toBe('same-origin');
});

test('execution start and return send explicit interleave linkage and both resume markers', async () => {
  const started = { id: 8, role: 'waiting_interleave', primary_session_id: 7, state: 'active' };
  const returned = { primary_session: { id: 7 }, interleave_session: { id: 8 } };
  const fetch = vi.fn()
    .mockResolvedValueOnce(new Response(JSON.stringify(started), { status: 201 }))
    .mockResolvedValueOnce(new Response(JSON.stringify(returned), { status: 200 }));
  vi.stubGlobal('fetch', fetch);

  await startExecutionSession({ activity_id: 4, role: 'waiting_interleave', primary_session_id: 7 });
  await returnToPrimary(8, { primary_resume_marker: 'Continue the outline', interleave_resume_marker: 'Resume at page four' });

  expect(fetch.mock.calls[0][0]).toBe('/v1/execution/sessions');
  expect(JSON.parse(fetch.mock.calls[0][1].body)).toEqual({ activity_id: 4, role: 'waiting_interleave', primary_session_id: 7 });
  expect(fetch.mock.calls[1][0]).toBe('/v1/execution/sessions/8/return-to-primary');
  expect(JSON.parse(fetch.mock.calls[1][1].body)).toEqual({ primary_resume_marker: 'Continue the outline', interleave_resume_marker: 'Resume at page four' });
});

test('replan acceptance sends only the reviewed content hash', async () => {
  const { acceptReplanProposal } = await import('./api');
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ id: 3, status: 'accepted' }), { status: 200 }));
  vi.stubGlobal('fetch', fetch);

  await acceptReplanProposal('2026-09-25', { id: 3, content_hash: 'abc' });

  expect(fetch).toHaveBeenCalledWith(
    '/v1/plans/2026-09-25/replan-proposals/3/accept',
    expect.objectContaining({ method: 'POST', body: '{"content_hash":"abc"}', credentials: 'same-origin' })
  );
});

test('stale replan acceptance surfaces the server conflict', async () => {
  const { acceptReplanProposal } = await import('./api');
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ error: { detail: 'plan changed after the proposal was prepared' } }), { status: 409 })));

  await expect(acceptReplanProposal('2026-09-25', { id: 3, content_hash: 'abc' })).rejects.toEqual(new APIError(409, 'plan changed after the proposal was prepared'));
});

test('pairing approval and device revocation send the empty JSON object the server requires', async () => {
  const { approvePairing, revokeDevice } = await import('./api');
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ status: 'approved' }), { status: 200 }));
  vi.stubGlobal('fetch', fetch);
  await approvePairing('pair-1');
  await revokeDevice('android-1');
  for (const call of fetch.mock.calls) {
    const init = call[1] as RequestInit;
    expect(init.body).toBe('{}');
    expect(new Headers(init.headers).get('Content-Type')).toBe('application/json');
  }
});

test('door refusals show the server message from {error, message}', async () => {
  const { createDoor } = await import('./api');
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ error: 'door_unavailable', message: 'A door is already open.' }), { status: 409 })));
  await expect(createDoor()).rejects.toEqual(new APIError(409, 'A door is already open.'));
});

test('a door is made with an empty object and read with or without a wrapper', async () => {
  const { createDoor } = await import('./api');
  const door = { id: 7, state: 'waiting' };
  const fetch = vi.fn()
    .mockResolvedValueOnce(new Response(JSON.stringify({ door }), { status: 200 }))
    .mockResolvedValueOnce(new Response(JSON.stringify(door), { status: 200 }));
  vi.stubGlobal('fetch', fetch);
  expect(await createDoor()).toEqual(door);
  expect(await createDoor()).toEqual(door);
  expect(fetch).toHaveBeenCalledWith('/v1/door', expect.objectContaining({ method: 'POST', body: '{}' }));
});

test('the budget reads today and the day snapshots, leaving out rows without a day', async () => {
  const { getBudget } = await import('./api');
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({
    budget: { enabled: true, day: '2026-11-26' },
    days: [{ day: '2026-11-25', budget: 150, spent: 40, debt_passed_on: 12, habits_done: 3, habits_missed: 1 }, { budget: 10 }]
  }), { status: 200 }));
  vi.stubGlobal('fetch', fetch);
  const result = await getBudget(30);
  expect(fetch).toHaveBeenCalledWith('/v1/budget?days=30', expect.anything());
  expect(result.today?.day).toBe('2026-11-26');
  expect(result.days).toEqual([{ day: '2026-11-25', budget: 150, spent: 40, debt_passed_on: 12, habits_done: 3, habits_missed: 1, settings: undefined }]);
});

test('a tick is sent for the budget day', async () => {
  const { setHabitDone } = await import('./api');
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({}), { status: 200 }));
  vi.stubGlobal('fetch', fetch);
  await setHabitDone(3, true, '2026-11-26');
  await setHabitDone(3, false);
  expect(fetch.mock.calls[0][0]).toBe('/v1/habits/3/tick');
  expect((fetch.mock.calls[0][1] as RequestInit).body).toBe('{"day":"2026-11-26"}');
  expect(fetch.mock.calls[1][0]).toBe('/v1/habits/3/untick');
  expect((fetch.mock.calls[1][1] as RequestInit).body).toBe('{}');
});

const json = (value: unknown) => new Response(JSON.stringify(value), { status: 200, headers: { 'Content-Type': 'application/json' } });
const settle = () => new Promise(resolve => setTimeout(resolve, 0));

test('a cached answer comes at once and is asked for again in the background', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  try {
    const fetch = vi.fn()
      .mockResolvedValueOnce(json({ habits: [{ id: 1, name: 'walk' }] }))
      .mockResolvedValueOnce(json({ habits: [{ id: 1, name: 'walk far' }] }));
    vi.stubGlobal('fetch', fetch);
    const fresh: string[] = [];
    const stop = onFresh(path => fresh.push(path));
    expect((await listHabits())[0].name).toBe('walk');
    vi.setSystemTime(Date.now() + 5_000);
    // The second read does not wait for the server.
    expect((await listHabits())[0].name).toBe('walk');
    await settle();
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(fresh).toEqual(['/v1/habits']);
    expect((await listHabits())[0].name).toBe('walk far');
    stop();
  } finally {
    vi.useRealTimers();
  }
});

test('an answer that did not change tells no one, and a just-fetched one is not asked for again', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  try {
    const fetch = vi.fn().mockImplementation(() => Promise.resolve(json({ reasons: ['to sleep'] })));
    vi.stubGlobal('fetch', fetch);
    const fresh: string[] = [];
    const stop = onFresh(path => fresh.push(path));
    await getReasons();
    await getReasons();
    expect(fetch).toHaveBeenCalledTimes(1);
    vi.setSystemTime(Date.now() + 5_000);
    await getReasons();
    await settle();
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(fresh).toEqual([]);
    stop();
  } finally {
    vi.useRealTimers();
  }
});

test('a change drops the cached answers it moves', async () => {
  const fetch = vi.fn().mockImplementation((path: string, init?: RequestInit) => {
    if (init?.method === 'PATCH') return Promise.resolve(json({ habit: { id: 1, name: 'run' } }));
    if (path === '/v1/habits') return Promise.resolve(json({ habits: [{ id: 1, name: fetch.mock.calls.length > 3 ? 'run' : 'walk' }] }));
    if (path.startsWith('/v1/budget')) return Promise.resolve(json({ today: null, days: [] }));
    return Promise.resolve(json({ reasons: [] }));
  });
  vi.stubGlobal('fetch', fetch);
  await listHabits();
  await getBudget(7);
  await updateHabit(1, { name: 'run' });
  const calls = fetch.mock.calls.length;
  expect((await listHabits())[0].name).toBe('run');
  await getBudget(7);
  // Both were fetched again, not taken from the cache.
  expect(fetch.mock.calls.length).toBe(calls + 2);
});

test('saving the reasons is never answered from the cache', async () => {
  const fetch = vi.fn()
    .mockResolvedValueOnce(json({ reasons: ['a'] }))
    .mockResolvedValueOnce(json({ reasons: ['b'] }))
    .mockResolvedValueOnce(json({ reasons: ['b'] }));
  vi.stubGlobal('fetch', fetch);
  expect(await getReasons()).toEqual(['a']);
  expect(await saveReasons(['b'])).toEqual(['b']);
  expect(await getReasons()).toEqual(['b']);
  expect(fetch).toHaveBeenCalledTimes(3);
});

test('the panel session is never cached', async () => {
  const fetch = vi.fn()
    .mockResolvedValueOnce(json({ authenticated: true }))
    .mockResolvedValueOnce(json({ authenticated: false }));
  vi.stubGlobal('fetch', fetch);
  expect(await panelSession()).toBe(true);
  expect(await panelSession()).toBe(false);
});

test('what a view changes in an answer never changes the cache', async () => {
  vi.stubGlobal('fetch', vi.fn().mockImplementation(() => Promise.resolve(json({ habits: [{ id: 1, name: 'walk' }] }))));
  const first = await listHabits();
  first[0].name = 'changed';
  expect((await listHabits())[0].name).toBe('walk');
});

test('a background answer refused for signing out empties the cache', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  try {
    const fetch = vi.fn()
      .mockResolvedValueOnce(json({ habits: [{ id: 1, name: 'walk' }] }))
      .mockResolvedValueOnce(new Response('{}', { status: 401 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({ error: { detail: 'signed out' } }), { status: 401 }));
    vi.stubGlobal('fetch', fetch);
    await listHabits();
    vi.setSystemTime(Date.now() + 5_000);
    await listHabits();
    await settle();
    await expect(listHabits()).rejects.toEqual(new APIError(401, 'signed out'));
  } finally {
    vi.useRealTimers();
  }
});

test('earn calls use the contract paths and bodies', async () => {
  const fetch = vi.fn().mockImplementation(() => Promise.resolve(json({})));
  vi.stubGlobal('fetch', fetch);
  await startSession({ kind: 'work', task_id: 3 });
  await stopSession(41, true);
  await answerSession(40, 'partly', 'read docs too');
  await setTaskDone(3, true, '2026-11-29');
  await updateTask(3, { default_minutes: 60 });
  await saveEarnPlan('2026-11-30', { dead: false, items: [{ task_id: 3, minutes: 45 }], confirm: true });
  const calls = fetch.mock.calls.map(([path, init]) => [path, init?.method, init?.body]);
  expect(calls).toEqual([
    ['/v1/earn/sessions', 'POST', JSON.stringify({ kind: 'work', task_id: 3 })],
    ['/v1/earn/sessions/41/stop', 'POST', JSON.stringify({ done: true })],
    ['/v1/earn/sessions/40/answer', 'POST', JSON.stringify({ answer: 'partly', note: 'read docs too' })],
    ['/v1/tasks/3/done', 'POST', JSON.stringify({ day: '2026-11-29' })],
    ['/v1/tasks/3', 'PATCH', JSON.stringify({ default_minutes: 60 })],
    ['/v1/earn/plan/2026-11-30', 'PUT', JSON.stringify({ dead: false, items: [{ task_id: 3, minutes: 45 }], confirm: true })]
  ]);
});

test('earn answers are read with or without their wrapper', async () => {
  const state = { enabled: true, day: '2026-11-29', tasks: [] };
  vi.stubGlobal('fetch', vi.fn()
    .mockResolvedValueOnce(json({ earn: state }))
    .mockResolvedValueOnce(json({ plan: { day: '2026-11-30', dead: true, items: null, confirmed: false } }))
    .mockResolvedValueOnce(json({ tasks: null })));
  expect(await getEarnToday()).toEqual(state);
  expect(await getEarnPlan('2026-11-30')).toEqual({ day: '2026-11-30', dead: true, items: [], confirmed: false });
  expect(await listTasks()).toEqual([]);
});

test('starting a session drops the cached earn state', async () => {
  const fetch = vi.fn()
    .mockResolvedValueOnce(json({ earn: { enabled: true, session: null } }))
    .mockResolvedValueOnce(json({ session: { id: 1 } }))
    .mockResolvedValueOnce(json({ earn: { enabled: true, session: { id: 1 } } }));
  vi.stubGlobal('fetch', fetch);
  await getEarnToday();
  await startSession({ kind: 'window' });
  expect((await getEarnToday())?.session).toEqual({ id: 1 });
});
