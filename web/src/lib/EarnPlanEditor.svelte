<script lang="ts">
  import { getEarnPlan, listTasks, saveEarnPlan, type EarnPlan, type EarnPlanItem, type Task } from './api';
  import { clampTarget, formatMinutes, planRange, suggestPlan } from './earn';

  // A day's plan: which tasks and how much of each, and whether it is a dead
  // day. It comes prefilled (the server's suggestion, or the tasks' usual
  // targets), so saving it is one tap. The minimum is offered only on a
  // dead day.
  export let day: string;
  export let confirmLabel = 'Save';
  export let onsaved: (plan: EarnPlan) => void = () => {};

  let tasks: Task[] = [];
  let plan: EarnPlan | null = null;
  let dead = false;
  let items: EarnPlanItem[] = [];
  let loadedDay = '';
  let busy = false;
  let error = '';
  let adding = '';

  $: if (day && day !== loadedDay) void load(day);

  async function load(target: string) {
    loadedDay = target;
    error = '';
    try {
      const [rows, saved] = await Promise.all([listTasks(), getEarnPlan(target)]);
      if (loadedDay !== target) return;
      tasks = rows;
      plan = saved;
      dead = saved.dead;
      items = saved.items?.length || saved.saved ? [...(saved.items ?? [])] : suggestPlan(rows, target, saved.dead);
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'Unable to load the plan.';
    }
  }

  const taskOf = (id: number) => tasks.find(task => task.id === id);

  function setDead(value: boolean) {
    dead = value;
    items = items.map(item => {
      const task = taskOf(item.task_id);
      if (!task) return item;
      return { ...item, minutes: value ? planRange(task, true).min : clampTarget(task, task.default_minutes, false) };
    });
  }

  function setMinutes(id: number, minutes: number) {
    items = items.map(item => (item.task_id === id ? { ...item, minutes } : item));
  }

  function remove(id: number) {
    items = items.filter(item => item.task_id !== id);
  }

  function add() {
    const task = taskOf(Number(adding));
    adding = '';
    if (!task || items.some(item => item.task_id === task.id)) return;
    items = [...items, { task_id: task.id, minutes: dead ? planRange(task, true).min : clampTarget(task, task.default_minutes, false) }];
  }

  async function save() {
    busy = true;
    error = '';
    try {
      plan = await saveEarnPlan(day, { dead, items, confirm: true });
      onsaved(plan);
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'The plan was not saved.';
    } finally {
      busy = false;
    }
  }

  $: rows = items.map(item => ({ item, task: taskOf(item.task_id) })).filter(row => row.task) as { item: EarnPlanItem; task: Task }[];
  $: addable = tasks.filter(task => !task.archived && !items.some(item => item.task_id === task.id));
</script>

<div class="plan-editor">
  <label class="dead"><input type="checkbox" checked={dead} on:change={(event) => setDead(event.currentTarget.checked)} /> Dead day</label>
  {#if !plan && !error}
    <div class="placeholder" aria-hidden="true"></div>
  {:else}
    <ul class="items">
      {#each rows as { item, task } (item.task_id)}
        {@const range = planRange(task, dead)}
        <li>
          <span class="title">{task.title}</span>
          <input type="range" min={range.min} max={range.max} step="5" value={item.minutes} aria-label="Minutes for {task.title}"
            on:input={(event) => setMinutes(task.id, Number(event.currentTarget.value))} />
          <span class="minutes">{formatMinutes(item.minutes)}</span>
          <button type="button" class="x" aria-label="Leave {task.title} out" on:click={() => remove(task.id)}>×</button>
        </li>
      {/each}
    </ul>
    {#if addable.length}
      <select bind:value={adding} on:change={add} aria-label="Add a task">
        <option value="">+ Task</option>
        {#each addable as task (task.id)}<option value={String(task.id)}>{task.title}</option>{/each}
      </select>
    {/if}
    {#if !tasks.length}<p class="muted small"><a href="#tasks">Add tasks</a> first.</p>{/if}
  {/if}
  <div class="actions">
    <button type="button" disabled={busy || !plan} on:click={save}>{confirmLabel}</button>
  </div>
  {#if error}<p class="error" role="alert">{error}</p>{/if}
</div>

<style>
  .plan-editor { display: grid; gap: 6px; }
  .dead { align-items: center; display: flex; font-size: .82rem; gap: 8px; min-height: 32px; }
  .items { list-style: none; margin: 0; padding: 0; }
  .items li { align-items: center; border-bottom: 1px solid var(--line); display: grid; gap: 8px; grid-template-columns: minmax(6em, 1fr) minmax(90px, 2fr) 5.5em 28px; min-height: 40px; }
  .title { font-size: .9rem; overflow-wrap: anywhere; }
  .minutes { font-size: .8rem; text-align: right; white-space: nowrap; }
  input[type='range'] { accent-color: var(--fg); width: 100%; }
  .x { background: none; border: 0; color: var(--muted); min-height: 28px; padding: 0; }
  .x:hover, .x:focus-visible { background: none; color: var(--fg); }
  select { justify-self: start; }
  .actions { display: flex; gap: 8px; margin-top: 2px; }
  .placeholder { background: var(--soft); height: 80px; opacity: .5; }
</style>
