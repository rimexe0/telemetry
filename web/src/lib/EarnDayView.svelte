<script lang="ts">
  import { getEarnDay, listSessions, listTasks, type EarnDay, type Pomodoro, type Task } from './api';
  import { answerLabels, formatMinutes, insightLines, nextDay, sessionMinutes, sessionTitle } from './earn';
  import { dayStart } from './health';
  import { clock } from './today';
  import EarnPlanEditor from './EarnPlanEditor.svelte';
  import SessionQuestion from './SessionQuestion.svelte';

  // A day's review: its tasks and levels, the pomodoros with what was seen
  // and the answers, habits, distraction minutes and breaks, the agent's
  // insight when one was written. Today's review ends with tomorrow's plan,
  // prefilled; a later day shows only its plan.
  export let day: string;
  export let today: string;

  let data: EarnDay | null = null;
  let sessions: Pomodoro[] = [];
  let tasks: Task[] = [];
  let loadedDay = '';
  let loading = false;
  let error = '';
  let saved = '';

  void listTasks().then(rows => { tasks = rows; }).catch(() => undefined);
  $: if (day && day !== loadedDay) void load(day);

  async function load(target: string) {
    loadedDay = target;
    saved = '';
    if (target > today) { data = null; sessions = []; return; }
    loading = true;
    try {
      const result = await getEarnDay(target);
      let rows = result?.review?.sessions ?? null;
      if (!rows) {
        const from = dayStart(target);
        rows = await listSessions(new Date(from), new Date(from + 28 * 3_600_000)).catch(() => []);
      }
      if (loadedDay !== target) return;
      data = result;
      sessions = [...rows].sort((a, b) => Date.parse(a.started_at) - Date.parse(b.started_at));
      error = '';
    } catch (cause) {
      if (loadedDay === target) error = cause instanceof Error ? cause.message : 'Unable to load the day.';
    } finally {
      if (loadedDay === target) loading = false;
    }
  }

  $: review = data?.review ?? null;
  $: habitsDone = (review?.habits ?? []).filter(habit => habit.done).length;
  $: work = sessions.filter(session => session.kind === 'work');
  $: planDay = day >= today ? (day === today ? nextDay(day) : day) : '';
</script>

<div class="earn-day" class:dim={loading}>
  {#if error}<p class="error" role="alert">{error}</p>{/if}

  {#if day <= today}
    <section class="card" aria-labelledby="review-label">
      <div class="card-head">
        <h2 id="review-label" class="card-label">{day === today ? 'Today' : 'The day'}</h2>
        {#if data?.dead}<span class="tag">dead day</span>{/if}
      </div>
      {#if !data && loading}
        <div class="placeholder" aria-hidden="true"></div>
      {:else if data}
        <ul class="facts">
          {#each data.tasks ?? [] as task (task.id)}
            <li><span>{task.title}</span><span class="muted small">{task.done ? 'done' : `level ${Math.min(3, task.level)} of 3`} · {formatMinutes(task.worked)} of {formatMinutes(task.target)}</span></li>
          {/each}
          {#if review?.habits?.length}<li><span>Habits</span><span class="muted small">{habitsDone} of {review.habits.length}</span></li>{/if}
          {#if typeof review?.distraction_minutes === 'number'}<li><span>Distractions</span><span class="muted small">{formatMinutes(review.distraction_minutes)}</span></li>{/if}
          {#if review?.breaks}<li><span>Breaks</span><span class="muted small">{review.breaks.taken} taken{review.breaks.urgent ? `, ${review.breaks.urgent} ended as urgent` : ''}</span></li>{/if}
          <li><span>Pomodoros</span><span class="muted small">{work.length}</span></li>
        </ul>
        {#if review?.insight}<p class="insight">{review.insight}</p>{/if}
      {:else}
        <p class="muted small">Unknown: nothing was recorded for this day.</p>
      {/if}
    </section>

    {#if sessions.length}
      <section class="card" aria-labelledby="sessions-label">
        <div class="card-head"><h2 id="sessions-label" class="card-label">Sessions</h2></div>
        <ol class="sessions">
          {#each sessions as session (session.id)}
            <li>
              <div class="head">
                <span class="time">{clock(session.started_at)}{session.ended_at ? `–${clock(session.ended_at)}` : ''}</span>
                <span class="title">{sessionTitle(session, tasks)}</span>
                <span class="muted small">{formatMinutes(sessionMinutes(session, Date.now()))}{session.half && !session.extended_at ? ' · half' : ''}{session.grayscale ? ' · grayscale' : ''}{session.done ? ' · done' : ''}{session.urgent_at ? ' · break ended as urgent' : ''}</span>
                {#if session.answer}<span class="answer">{answerLabels[session.answer] ?? session.answer}</span>{/if}
              </div>
              {#if session.note}<p class="small note">{session.note}</p>{/if}
              {#each insightLines(session.insights) as line}<p class="muted small">{line}</p>{/each}
              {#if session.kind === 'work' && !session.answer && session.ended_at}
                <SessionQuestion sessionId={session.id} task={sessionTitle(session, tasks)} seen={insightLines(session.insights).length ? null : session.seen} insights={null} onanswered={() => { loadedDay = ''; }} />
              {/if}
            </li>
          {/each}
        </ol>
      </section>
    {/if}
  {/if}

  {#if planDay}
    <section class="card" aria-labelledby="plan-label">
      <div class="card-head"><h2 id="plan-label" class="card-label">{day === today ? 'Tomorrow' : 'Plan'}</h2>{#if saved}<span class="muted small" role="status">{saved}</span>{/if}</div>
      <EarnPlanEditor day={planDay} onsaved={() => { saved = 'Saved'; }} />
    </section>
  {/if}
</div>

<style>
  .earn-day { max-width: 720px; transition: opacity .15s; }
  .dim { opacity: .6; }
  .facts, .sessions { list-style: none; margin: 4px 0 0; padding: 0; }
  .facts li { align-items: baseline; border-bottom: 1px solid var(--line); display: flex; gap: 10px; justify-content: space-between; min-height: 34px; padding: 6px 0; }
  .facts li:last-child { border-bottom: 0; }
  .sessions li { border-bottom: 1px solid var(--line); padding: 8px 0; }
  .sessions li:last-child { border-bottom: 0; }
  .head { align-items: baseline; display: flex; flex-wrap: wrap; gap: 4px 10px; }
  .time { font-size: .8rem; white-space: nowrap; }
  .title { flex: 1; font-size: .9rem; min-width: 6em; overflow-wrap: anywhere; }
  .answer { border: 1px solid var(--line); font-size: .7rem; padding: 0 5px; }
  .note { border-left: 3px solid var(--line); padding-left: 8px; }
  .insight { border-left: 3px solid var(--fg); font-size: .85rem; margin-top: 8px; padding-left: 8px; }
  .tag { border: 1px solid var(--line); font-size: .68rem; padding: 0 4px; text-transform: uppercase; }
  .placeholder { background: var(--soft); height: 90px; opacity: .5; }
</style>
