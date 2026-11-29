import { describe, expect, it } from 'vitest';
import type { EarnSettings, Task } from './api';
import { clampTarget, earnInForce, earnLooser, gateText, habitGroups, insightLines, nextDay, nextUnlockText, normalizeEarn, planRange, servesText, suggestPlan } from './earn';

const on = (change: Partial<EarnSettings> = {}): Partial<EarnSettings> => ({ enabled: true, ...change });
const task = (id: number, change: Partial<Task> = {}): Task => ({ id, title: `Task ${id}`, kind: 'progressing', min_minutes: 10, max_minutes: 120, default_minutes: 60, position: id, ...change });

describe('normalized settings', () => {
  it('fills the zero fields as the contract says', () => {
    const value = normalizeEarn({ enabled: true, work_minutes: 30 });
    expect(value.free_minutes).toBe(30);
    expect(value.free_break_minutes).toBe(5);
    expect(value.window_minutes).toBe(15);
    expect(value.recovery_minutes).toBe(7);
    expect(value.long_break_minutes).toBe(15);
  });
  it('uses the waiting settings once their time came', () => {
    const now = new Date('2026-11-30T08:00:00Z');
    const earn = normalizeEarn(on());
    const next = normalizeEarn(on({ window_minutes: 20 }));
    expect(earnInForce({ earn, earn_next: next, earn_next_from: '2026-11-30T05:00:00Z' }, now)).toBe(next);
    expect(earnInForce({ earn, earn_next: next, earn_next_from: '2026-11-30T09:00:00Z' }, now)).toBe(earn);
  });
});

describe('what is looser', () => {
  const current = on({ required: [{ kind: 'group', id: 'Morning routine' }], rules: [{ item: { kind: 'group', id: 'Morning routine' }, minutes: 12, grayscale: true, until: '11:00' }], recovery: ['Go outside'] });
  it('switching off, shorter work or breaks, longer free stretch', () => {
    expect(earnLooser(current, { ...current, enabled: false })).toBe(true);
    expect(earnLooser(current, { ...current, work_minutes: 20 })).toBe(true);
    expect(earnLooser(current, { ...current, break_minutes: 3 })).toBe(true);
    expect(earnLooser(current, { ...current, wind_down_minutes: 1 })).toBe(true);
    expect(earnLooser(current, { ...current, free_minutes: 40 })).toBe(true);
  });
  it('more minutes, fewer required, a rule less strict, a new calm thing', () => {
    expect(earnLooser(current, { ...current, window_minutes: 20 })).toBe(true);
    expect(earnLooser(current, { ...current, required: [] })).toBe(true);
    expect(earnLooser(current, { ...current, rules: [{ ...current.rules![0], minutes: 15 }] })).toBe(true);
    expect(earnLooser(current, { ...current, rules: [{ ...current.rules![0], grayscale: false }] })).toBe(true);
    expect(earnLooser(current, { ...current, rules: [{ ...current.rules![0], until: '12:00' }] })).toBe(true);
    expect(earnLooser(current, { ...current, rules: [{ ...current.rules![0], until: undefined }] })).toBe(true);
    expect(earnLooser(current, { ...current, rules: [...current.rules!, { item: { kind: 'habit', id: '3' }, minutes: 5 }] })).toBe(true);
    expect(earnLooser(current, { ...current, recovery: ['Go outside', 'Shower'] })).toBe(true);
  });
  it('stricter changes and turning it on apply at once', () => {
    expect(earnLooser(current, { ...current, work_minutes: 30, break_minutes: 10, free_minutes: 25, window_minutes: 12 })).toBe(false);
    // A longer pomodoro also lengthens the window worked out from it.
    expect(earnLooser(current, { ...current, work_minutes: 30 })).toBe(true);
    expect(earnLooser(current, { ...current, required: [...current.required!, { kind: 'habit', id: '1' }] })).toBe(false);
    expect(earnLooser(current, { ...current, rules: [] })).toBe(false);
    expect(earnLooser(current, { ...current, recovery: [] })).toBe(false);
    expect(earnLooser({ enabled: false }, on({ window_minutes: 60 }))).toBe(false);
    expect(earnLooser(current, { ...current })).toBe(false);
  });
});

describe('progress words', () => {
  it('says the work left to the next unlock, never a ratio', () => {
    expect(nextUnlockText({ done: false, level: 0, next_level_in: 12 }, 25)).toBe('half a pomodoro → next unlock');
    expect(nextUnlockText({ done: false, level: 1, next_level_in: 20 }, 25)).toBe('one more pomodoro → next unlock');
    expect(nextUnlockText({ done: false, level: 2, next_level_in: 50 }, 25)).toBe('2 more pomodoros → next unlock');
    expect(nextUnlockText({ done: true, level: 3, next_level_in: 0 }, 25)).toBe('done for today');
  });
  it('names what the gate waits for', () => {
    expect(gateText([{ kind: 'group', id: 'Morning routine' }, { kind: 'habit', id: '2', name: 'Anki' }, { kind: 'habit', id: '3', done: true }])).toBe('Morning routine, Anki');
    expect(gateText([{ kind: 'task', id: '4' }], [], [{ id: 4, title: 'Japanese' }])).toBe('Japanese');
    expect(gateText([])).toBe('any one habit');
  });
  it('reads insights as facts', () => {
    expect(insightLines({ items: [{ name: 'ankiweb.net', minutes: 12 }, { name: 'YouTube', minutes: 0 }], target_share: 0.8, covered_attempts: 1, rabbit_hole: { name: 'wikipedia.org', minutes: 6 } }))
      .toEqual(['ankiweb.net 12 min', '80% on the task\'s known places', '1 distraction attempt covered', 'Rabbit hole? wikipedia.org, 6 min']);
    expect(insightLines(null)).toEqual([]);
  });
});

describe('plans', () => {
  it('offers the minimum only on a dead day', () => {
    expect(planRange(task(1), true)).toEqual({ min: 10, max: 120 });
    expect(planRange(task(1), false)).toEqual({ min: 35, max: 120 });
    expect(clampTarget(task(1), 5, false)).toBe(35);
    expect(clampTarget(task(1), 500, true)).toBe(120);
  });
  it('suggests the weekday, progressing and open one-off tasks', () => {
    const tasks = [
      task(1, { kind: 'repeating', weekdays: [1] }),
      task(2, { kind: 'repeating', weekdays: [2] }),
      task(3),
      task(4, { kind: 'one_off' }),
      task(5, { kind: 'one_off' }),
      task(6, { archived: true })
    ];
    // 2026-11-30 is a Monday.
    expect(suggestPlan(tasks, '2026-11-30', false, [5]).map(item => item.task_id)).toEqual([1, 3, 4]);
    expect(suggestPlan(tasks, '2026-11-30', true)[0].minutes).toBe(10);
    expect(suggestPlan(tasks, '2026-11-30', false)[0].minutes).toBe(60);
  });
  it('counts days and groups', () => {
    expect(nextDay('2026-11-30')).toBe('2026-12-01');
    expect(habitGroups([{ group: 'Morning routine' }, { group: ' Morning routine ' }, { group: 'Evening' }, { group: 'Old', archived: true }, {}])).toEqual(['Morning routine', 'Evening']);
    expect(servesText({ serves: [2, 3, 9] }, [{ id: 2, title: 'Money', serves: [], position: 0 }, { id: 3, title: 'Gone', serves: [], position: 1, archived: true }])).toBe('Money');
  });
});
