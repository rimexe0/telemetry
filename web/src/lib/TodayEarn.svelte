<script lang="ts">
  import { onDestroy } from 'svelte';
  import { listHabits, listTasks, recoveryDone, setTaskDone, startSession, stopSession, urgentBreak, type EarnState, type Habit, type Task } from './api';
  import { formatMinutes, gateText, minutesLeft, nextUnlockText } from './earn';
  import { clock } from './today';
  import EarnPlanEditor from './EarnPlanEditor.svelte';
  import SessionQuestion from './SessionQuestion.svelte';

  // Today with earned distractions: the plan until it is confirmed, the
  // running pomodoro, the question, the tasks with the work left to the next
  // unlock, and what is open to spend. In a break only the break shows.
  export let state: EarnState;
  export let onchange: () => void = () => {};

  let tasks: Task[] = [];
  let habits: Habit[] = [];
  let busy = false;
  let error = '';
  let now = Date.now();

  void listTasks().then(rows => { tasks = rows; }).catch(() => undefined);
  void listHabits().then(rows => { habits = rows; }).catch(() => undefined);
  const tick = setInterval(() => {
    now = Date.now();
    // A phase that ended moves on at the server: ask again.
    const end = session?.phase === 'break' ? session.break_end : session?.phase_end;
    if (end && Date.parse(end) <= now && !busy) onchange();
  }, 5_000);
  onDestroy(() => clearInterval(tick));

  async function act(work: () => Promise<unknown>) {
    busy = true;
    error = '';
    try {
      await work();
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'That did not go through.';
    } finally {
      busy = false;
      onchange();
    }
  }

  $: session = state.session;
  $: settings = state.settings;
  $: work = settings?.work_minutes || 25;
  $: running = !!session && session.phase !== 'break';
  $: inBreak = session?.phase === 'break';
  $: sessionTask = session?.task_id ? (state.tasks ?? []).find(task => task.id === session?.task_id) : undefined;
  $: question = !inBreak ? state.question : null;
  $: bank = state.bank ?? { minutes: 0, grayscale_minutes: 0, expires: [] };
  $: colour = Math.max(0, bank.minutes - (bank.grayscale_minutes ?? 0));
  $: canOpen = state.gate?.met && !session && bank.minutes > 0;
  $: leftNow = minutesLeft(session?.phase_end ?? session?.work_end, now);
  $: phaseLabel = !session ? '' : session.phase === 'wind_down' ? 'Winding down' : session.kind === 'window' ? 'Open' : session.kind === 'free' ? 'Free' : session.half ? 'Half pomodoro' : `Pomodoro${session.number ? ` ${session.number}` : ''}`;
</script>

{#if inBreak && session}
  <section class="card break-card" aria-labelledby="break-label">
    <div class="card-head">
      <h2 id="break-label" class="card-label">Break</h2>
      {#if session.break_end}<span class="muted small">until {clock(session.break_end)}</span>{/if}
    </div>
    <div class="calm" aria-hidden="true"><span></span></div>
    <button type="button" class="quiet-button" disabled={busy} on:click={() => act(urgentBreak)}>Urgent</button>
  </section>
{:else}
  {#if !state.confirmed}
    <section class="card" aria-labelledby="plan-label">
      <div class="card-head"><h2 id="plan-label" class="card-label">Today's plan</h2></div>
      <EarnPlanEditor day={state.day} confirmLabel="Start the day" onsaved={onchange} />
    </section>
  {/if}

  {#if running && session}
    <section class="card session-card" aria-labelledby="session-label">
      <div class="card-head">
        <h2 id="session-label" class="card-label">{phaseLabel}</h2>
        <span class="muted small">{formatMinutes(leftNow)} left</span>
      </div>
      {#if session.kind === 'work'}
        <p class="line">{sessionTask?.title ?? 'Work'}</p>
        <div class="session-actions">
          <button type="button" disabled={busy} on:click={() => act(() => stopSession(session.id, true))}>Done</button>
          <button type="button" class="link-button" disabled={busy} on:click={() => act(() => stopSession(session.id, false))}>stop</button>
        </div>
      {:else}
        <p class="line">Distractions open{session.grayscale || state.dead ? ', grayscale' : ''}</p>
      {/if}
    </section>
  {/if}

  {#if question}
    <section class="card" aria-label="Question">
      <SessionQuestion sessionId={question.session_id} task={question.task} seen={question.seen} insights={question.insights} onanswered={onchange} />
    </section>
  {/if}

  <section class="card" aria-labelledby="tasks-label">
    <div class="card-head">
      <h2 id="tasks-label" class="card-label">Tasks</h2>
      <a class="muted small" href="#tasks">Edit</a>
    </div>
    {#if !(state.tasks ?? []).length}
      <p class="muted small">{state.confirmed ? 'No tasks in today\'s plan.' : ''}</p>
    {:else}
      <ul class="tasks">
        {#each state.tasks ?? [] as task (task.id)}
          <li class:done={task.done}>
            <div class="row">
              <span class="title">{task.title}</span>
              {#if task.done}
                <span class="muted small">done</span>
                <button type="button" class="link-button" disabled={busy} on:click={() => act(() => setTaskDone(task.id, false, state.day))}>undo</button>
              {:else}
                <button type="button" disabled={busy || !!session} on:click={() => act(() => startSession({ kind: 'work', task_id: task.id }))}>Start</button>
              {/if}
            </div>
            <div class="row sub">
              <span class="levels" aria-label="Level {Math.min(3, task.level)} of 3">
                {#each [1, 2, 3] as level}<i class:on={task.level >= level}></i>{/each}
              </span>
              <span class="muted small">{task.goal ? `${task.goal} · ` : ''}{nextUnlockText(task, work)}</span>
            </div>
          </li>
        {/each}
      </ul>
    {/if}
  </section>

  <section class="card" aria-labelledby="open-label">
    <div class="card-head">
      <h2 id="open-label" class="card-label">Distractions</h2>
      {#if state.dead}<span class="tag">dead day</span>{/if}
    </div>
    {#if state.free && !state.dead}
      <p class="line">Free until bedtime</p>
      <p class="muted small">Still with breaks.</p>
    {:else}
      <div class="row">
        <p class="line"><strong>{formatMinutes(bank.minutes)}</strong>{#if bank.grayscale_minutes && colour}<span class="muted small after">· {formatMinutes(bank.grayscale_minutes)} grayscale</span>{:else if bank.grayscale_minutes}<span class="muted small after">grayscale</span>{/if}</p>
        <button type="button" disabled={busy || !canOpen} on:click={() => act(() => startSession({ kind: 'window' }))}>Open</button>
      </div>
      {#each bank.expires ?? [] as expiry}
        <p class="muted small">{formatMinutes(expiry.minutes)} gone at {clock(expiry.at)}</p>
      {/each}
      {#if !state.gate?.met}
        <p class="muted small">Opens after {state.dead ? 'one calm thing' : gateText(state.gate?.needs, habits, tasks)}</p>
      {/if}
    {/if}
    {#if state.dead && (state.recovery ?? []).length}
      <ul class="calm-things">
        {#each state.recovery ?? [] as thing (thing.item)}
          <li><label><input type="checkbox" checked={thing.done} disabled={busy || thing.done} on:change={() => act(() => recoveryDone(thing.item))} /> {thing.item}</label></li>
        {/each}
      </ul>
    {/if}
  </section>
{/if}
{#if error}<p class="error" role="alert">{error}</p>{/if}

<style>
  .line { font-size: 1.05rem; margin: 4px 0; overflow-wrap: anywhere; }
  .line strong { font-size: 1.2rem; letter-spacing: -.03em; }
  .after { margin-left: .5em; }
  .row { align-items: center; display: flex; gap: 8px; justify-content: space-between; }
  .tasks { list-style: none; margin: 4px 0 0; padding: 0; }
  .tasks li { border-bottom: 1px solid var(--line); padding: 4px 0 8px; }
  .tasks li:last-child { border-bottom: 0; padding-bottom: 2px; }
  .tasks .row { min-height: 40px; }
  .tasks .sub { justify-content: flex-start; min-height: 0; }
  .title { flex: 1; font-size: .95rem; min-width: 0; overflow-wrap: anywhere; }
  li.done .title { color: var(--muted); }
  .levels { display: inline-flex; gap: 3px; }
  .levels i { border: 1px solid var(--fg); display: block; height: 8px; width: 14px; }
  .levels i.on { background: var(--fg); }
  .tag { border: 1px solid var(--line); font-size: .68rem; padding: 0 4px; text-transform: uppercase; }
  .link-button { background: none; border: 0; color: var(--muted); cursor: pointer; font-size: .78rem; min-height: 30px; padding: 0 4px; text-decoration: underline; }
  .link-button:hover:not(:disabled), .link-button:focus-visible { background: none; color: var(--fg); }
  .session-actions { align-items: center; display: flex; gap: 10px; margin-top: 6px; }
  .calm-things { list-style: none; margin: 6px 0 0; padding: 0; }
  .calm-things label { align-items: center; display: flex; font-size: .9rem; gap: 10px; min-height: 40px; }
  .break-card { display: grid; gap: 14px; padding-bottom: 16px; }
  .break-card button { justify-self: start; }
  /* A slow sweep that shows time passing, without numbers to stare at. */
  .calm { background: var(--soft); height: 4px; overflow: hidden; position: relative; width: 100%; }
  .calm span { animation: calm 12s ease-in-out infinite alternate; background: var(--muted); display: block; height: 100%; width: 30%; }
  @keyframes calm { from { transform: translateX(-10%); } to { transform: translateX(240%); } }
  @media (prefers-reduced-motion: reduce) { .calm span { animation: none; } }
</style>
