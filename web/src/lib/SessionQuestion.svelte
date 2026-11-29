<script lang="ts">
  import { answerSession, type Answer, type SeenItem, type SessionInsights } from './api';
  import { formatMinutes, insightLines } from './earn';

  // "Was this for <task>?" with what was seen in the session. Never shown in
  // a break; the caller leaves it out then.
  export let sessionId: number;
  export let task = '';
  export let seen: SeenItem[] | null | undefined = [];
  export let insights: SessionInsights | null | undefined = null;
  export let onanswered: () => void = () => {};

  let note = '';
  let busy = false;
  let error = '';

  async function answer(value: Answer) {
    busy = true;
    error = '';
    try {
      await answerSession(sessionId, value, note.trim());
      note = '';
      onanswered();
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'The answer was not saved.';
    } finally {
      busy = false;
    }
  }

  $: seenLine = (seen ?? []).filter(item => item.minutes > 0).slice(0, 4).map(item => `${item.name} ${formatMinutes(item.minutes)}`).join(' · ');
  $: lines = insightLines(insights).filter(line => line !== seenLine);
</script>

<div class="question">
  <p class="ask">Was this for <strong>{task || 'the task'}</strong>?</p>
  {#if seenLine}<p class="muted small">{seenLine}</p>{/if}
  {#each lines as line}<p class="muted small">{line}</p>{/each}
  <form class="answers" on:submit|preventDefault>
    <input class="note" placeholder="Note" maxlength="300" bind:value={note} aria-label="Note" />
    <button type="button" disabled={busy} on:click={() => answer('yes')}>Yes</button>
    <button type="button" class="quiet-button" disabled={busy} on:click={() => answer('partly')}>Partly</button>
    <button type="button" class="quiet-button" disabled={busy} on:click={() => answer('no')}>No</button>
  </form>
  {#if error}<p class="error" role="alert">{error}</p>{/if}
</div>

<style>
  .question { border-left: 3px solid var(--fg); margin: 6px 0; padding-left: 10px; }
  .ask { margin: 2px 0 4px; }
  .answers { align-items: center; display: flex; flex-wrap: wrap; gap: 6px; margin-top: 6px; }
  .note { flex: 1 1 8em; min-width: 6em; }
</style>
