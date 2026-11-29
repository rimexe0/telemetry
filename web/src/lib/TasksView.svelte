<script lang="ts">
  import { whenFresh } from './fresh';
  import { createGoal, createTask, listGoals, listTasks, updateGoal, updateTask, type Goal, type Task, type TaskInput, type TaskKind } from './api';
  import { formatMinutes, kindLabel, servesText, taskKinds } from './earn';
  import { normalizeWeekdays, weekdays, weekdaysText } from './habits';

  // Goals and the tasks that serve them, the owner's own: nothing is seeded.
  // Content first; a small Edit makes the same rows editable in place. The
  // numbers beyond the usual minutes sit under Advanced.
  let goals: Goal[] = [];
  let tasks: Task[] = [];
  let loaded = false;
  let busy = false;
  let error = '';
  let editingGoals = false;
  let editingTasks = false;
  $: editing = editingGoals || editingTasks;

  let newGoal = '';
  let newTask = '';
  let newTaskGoal = '';
  let newTaskKind: TaskKind = 'repeating';
  let newTaskMinutes: number | null = null;

  // Drafts by id while editing.
  let goalDrafts: Record<number, { title: string; serves: number[] }> = {};
  let taskDrafts: Record<number, TaskDraft> = {};
  type TaskDraft = { title: string; goal: string; kind: TaskKind; days: number[]; min: number; max: number; usual: number; level2: number | null; level3: number | null; notes: string };

  void load();
  whenFresh(load);

  async function load() {
    try {
      [goals, tasks] = await Promise.all([listGoals(), listTasks()]);
      error = '';
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'Unable to load goals and tasks.';
    } finally {
      loaded = true;
    }
  }

  async function act(work: () => Promise<unknown>) {
    busy = true;
    error = '';
    try {
      await work();
      await load();
      if (editing) startEditing();
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'The change was not saved.';
    } finally {
      busy = false;
    }
  }

  // Fresh drafts from what is saved; a row with unsaved changes keeps its draft.
  function startEditing() {
    goalDrafts = Object.fromEntries(goals.map(goal => [goal.id, goalDrafts[goal.id] && Object.keys(goalChange(goal)).length ? goalDrafts[goal.id] : { title: goal.title, serves: [...(goal.serves ?? [])] }]));
    taskDrafts = Object.fromEntries(tasks.map(task => [task.id, taskDrafts[task.id] && Object.keys(taskChange(task)).length ? taskDrafts[task.id] : {
      title: task.title, goal: task.goal_id ? String(task.goal_id) : '', kind: task.kind,
      days: task.weekdays?.length ? normalizeWeekdays(task.weekdays) : weekdays.map(item => item.day),
      min: task.min_minutes, max: task.max_minutes, usual: task.default_minutes,
      level2: task.level2_minutes ?? null, level3: task.level3_minutes ?? null, notes: task.notes ?? ''
    }]));
  }

  const sorted = <T extends { position: number; id: number; archived?: boolean }>(rows: T[]) => rows.filter(row => !row.archived).sort((a, b) => a.position - b.position || a.id - b.id);
  $: activeGoals = sorted(goals);
  $: activeTasks = sorted(tasks);
  $: archivedTasks = tasks.filter(task => task.archived);
  $: archivedGoals = goals.filter(goal => goal.archived);
  const goalTitle = (id: number | null | undefined) => goals.find(goal => goal.id === id)?.title ?? '';

  const addGoal = () => act(async () => {
    await createGoal({ title: newGoal.trim(), serves: [], position: activeGoals.length });
    newGoal = '';
  });

  // A new task's range is just its usual minutes until the owner widens it under Advanced.
  const addTask = () => act(async () => {
    const usual = Math.round(Number(newTaskMinutes));
    await createTask({ title: newTask.trim(), kind: newTaskKind, goal_id: newTaskGoal ? Number(newTaskGoal) : null,
      weekdays: [], min_minutes: usual, max_minutes: usual, default_minutes: usual, position: activeTasks.length });
    newTask = '';
    newTaskMinutes = null;
  });

  function goalChange(goal: Goal) {
    const draft = goalDrafts[goal.id];
    const change: Partial<Goal> = {};
    if (draft.title.trim() && draft.title.trim() !== goal.title) change.title = draft.title.trim();
    const serves = [...draft.serves].sort((a, b) => a - b);
    if (JSON.stringify(serves) !== JSON.stringify([...(goal.serves ?? [])].sort((a, b) => a - b))) change.serves = serves;
    return change;
  }

  function taskChange(task: Task): TaskInput {
    const draft = taskDrafts[task.id];
    const change: TaskInput = {};
    if (draft.title.trim() && draft.title.trim() !== task.title) change.title = draft.title.trim();
    const goal = draft.goal ? Number(draft.goal) : null;
    if (goal !== (task.goal_id ?? null)) change.goal_id = goal;
    if (draft.kind !== task.kind) change.kind = draft.kind;
    const days = normalizeWeekdays(draft.days);
    if (JSON.stringify(days) !== JSON.stringify(normalizeWeekdays(task.weekdays ?? []))) change.weekdays = days;
    if (draft.min !== task.min_minutes) change.min_minutes = draft.min;
    if (draft.max !== task.max_minutes) change.max_minutes = draft.max;
    if (draft.usual !== task.default_minutes) change.default_minutes = draft.usual;
    if ((draft.level2 || null) !== (task.level2_minutes ?? null)) change.level2_minutes = draft.level2 || null;
    if ((draft.level3 || null) !== (task.level3_minutes ?? null)) change.level3_minutes = draft.level3 || null;
    if (draft.notes !== (task.notes ?? '')) change.notes = draft.notes;
    return change;
  }

  const saveGoal = (goal: Goal) => act(() => updateGoal(goal.id, goalChange(goal)));
  const saveTask = (task: Task) => act(() => updateTask(task.id, taskChange(task)));
  const archiveGoal = (goal: Goal, value: boolean) => act(() => updateGoal(goal.id, { archived: value }));
  const archiveTask = (task: Task, value: boolean) => act(() => updateTask(task.id, { archived: value }));

  function taskLine(task: Task): string {
    const parts = [kindLabel(task.kind)];
    if (task.kind === 'repeating') parts.push(weekdaysText(task.weekdays));
    parts.push(formatMinutes(task.default_minutes));
    return parts.join(' · ');
  }

  function rangeValid(draft: TaskDraft): boolean {
    return draft.min > 0 && draft.min <= draft.usual && draft.usual <= draft.max;
  }

  $: goalDirty = Object.fromEntries(goals.map(goal => [goal.id, !!goalDrafts[goal.id] && Object.keys(goalChange(goal)).length > 0]));
  $: taskDirty = Object.fromEntries(tasks.map(task => [task.id, !!taskDrafts[task.id] && Object.keys(taskChange(task)).length > 0]));
</script>

<div class="tasks-view">
  {#if error}<p class="error" role="alert">{error}</p>{/if}

  <section class="card" aria-labelledby="goals-label">
    <div class="card-head">
      <h2 id="goals-label" class="card-label">Goals</h2>
      <button type="button" class="link-button" on:click={() => { if (!editingGoals) startEditing(); editingGoals = !editingGoals; }}>{editingGoals ? 'Done' : 'Edit'}</button>
    </div>
    {#if !loaded}
      <div class="placeholder" aria-hidden="true"></div>
    {:else}
      <ul class="rows">
        {#each activeGoals as goal (goal.id)}
          <li>
            {#if editingGoals && goalDrafts[goal.id]}
              <form class="edit" on:submit|preventDefault={() => saveGoal(goal)}>
                <input class="grow" maxlength="120" aria-label="Goal" bind:value={goalDrafts[goal.id].title} />
                {#if activeGoals.length > 1}
                  <fieldset class="chips">
                    <legend class="muted small">serves</legend>
                    {#each activeGoals.filter(other => other.id !== goal.id) as other (other.id)}
                      <label><input type="checkbox" bind:group={goalDrafts[goal.id].serves} value={other.id} /> {other.title}</label>
                    {/each}
                  </fieldset>
                {/if}
                <span class="buttons">
                  <button disabled={busy || !goalDirty[goal.id] || !goalDrafts[goal.id].title.trim()}>Save</button>
                  <button type="button" class="quiet-button" disabled={busy} on:click={() => archiveGoal(goal, true)}>Archive</button>
                </span>
              </form>
            {:else}
              <span class="title">{goal.title}</span>
              {#if servesText(goal, goals)}<span class="muted small">→ {servesText(goal, goals)}</span>{/if}
            {/if}
          </li>
        {/each}
      </ul>
      {#if editingGoals}
        <form class="row" on:submit|preventDefault={addGoal}>
          <input class="grow" placeholder="New goal" maxlength="120" bind:value={newGoal} aria-label="New goal" />
          <button disabled={busy || !newGoal.trim()}>Add</button>
        </form>
        {#if archivedGoals.length}
          <details><summary class="small">Archived ({archivedGoals.length})</summary>
            <ul class="rows">{#each archivedGoals as goal (goal.id)}<li><span class="title">{goal.title}</span><span class="buttons"><button class="quiet-button" disabled={busy} on:click={() => archiveGoal(goal, false)}>Bring back</button></span></li>{/each}</ul>
          </details>
        {/if}
      {:else if !activeGoals.length}
        <p class="muted small">No goals yet.</p>
      {/if}
    {/if}
  </section>

  <section class="card" aria-labelledby="tasks-label">
    <div class="card-head">
      <h2 id="tasks-label" class="card-label">Tasks</h2>
      <button type="button" class="link-button" on:click={() => { if (!editingTasks) startEditing(); editingTasks = !editingTasks; }}>{editingTasks ? 'Done' : 'Edit'}</button>
    </div>
    {#if !loaded}
      <div class="placeholder" aria-hidden="true"></div>
    {:else}
      <ul class="rows">
        {#each activeTasks as task (task.id)}
          <li>
            {#if editingTasks && taskDrafts[task.id]}
              {@const draft = taskDrafts[task.id]}
              <form class="edit" on:submit|preventDefault={() => saveTask(task)}>
                <input class="grow" maxlength="120" aria-label="Task" bind:value={taskDrafts[task.id].title} />
                <select aria-label="Goal" bind:value={taskDrafts[task.id].goal}>
                  <option value="">No goal</option>
                  {#each activeGoals as goal (goal.id)}<option value={String(goal.id)}>{goal.title}</option>{/each}
                </select>
                <select aria-label="Kind" bind:value={taskDrafts[task.id].kind}>
                  {#each taskKinds as kind}<option value={kind.kind}>{kind.label}</option>{/each}
                </select>
                {#if draft.kind === 'repeating'}
                  <fieldset class="chips">
                    <legend class="sr-only">Days</legend>
                    {#each weekdays as item}<label title={item.long}><input type="checkbox" bind:group={taskDrafts[task.id].days} value={item.day} /> {item.short}</label>{/each}
                  </fieldset>
                {/if}
                <label class="num">Usually <input type="number" min="1" max="1440" bind:value={taskDrafts[task.id].usual} /> min</label>
                <details class="advanced">
                  <summary class="small">Advanced</summary>
                  <div class="nums">
                    <label class="num">Minimum <input type="number" min="1" max="1440" bind:value={taskDrafts[task.id].min} /></label>
                    <label class="num">Maximum <input type="number" min="1" max="1440" bind:value={taskDrafts[task.id].max} /></label>
                    <label class="num">Level 2 at <input type="number" min="0" max="1440" placeholder="half" bind:value={taskDrafts[task.id].level2} /></label>
                    <label class="num">Level 3 at <input type="number" min="0" max="1440" placeholder="target" bind:value={taskDrafts[task.id].level3} /></label>
                  </div>
                  <textarea rows="2" maxlength="2000" placeholder="Notes" aria-label="Notes" bind:value={taskDrafts[task.id].notes}></textarea>
                </details>
                <span class="buttons">
                  <button disabled={busy || !taskDirty[task.id] || !draft.title.trim() || !rangeValid(draft)}>Save</button>
                  <button type="button" class="quiet-button" disabled={busy} on:click={() => archiveTask(task, true)}>Archive</button>
                </span>
                {#if !rangeValid(draft)}<span class="muted small">Minimum ≤ usually ≤ maximum.</span>{/if}
              </form>
            {:else}
              <span class="title">{task.title}</span>
              <span class="muted small">{goalTitle(task.goal_id) ? `${goalTitle(task.goal_id)} · ` : ''}{taskLine(task)}</span>
            {/if}
          </li>
        {/each}
      </ul>
      {#if editingTasks}
        <form class="row" on:submit|preventDefault={addTask}>
          <input class="grow" placeholder="New task" maxlength="120" bind:value={newTask} aria-label="New task" />
          <select aria-label="Kind" bind:value={newTaskKind}>{#each taskKinds as kind}<option value={kind.kind}>{kind.label}</option>{/each}</select>
          {#if activeGoals.length}
            <select aria-label="Goal" bind:value={newTaskGoal}><option value="">No goal</option>{#each activeGoals as goal (goal.id)}<option value={String(goal.id)}>{goal.title}</option>{/each}</select>
          {/if}
          <label class="num">Usually <input type="number" min="1" max="1440" required bind:value={newTaskMinutes} /> min</label>
          <button disabled={busy || !newTask.trim() || !newTaskMinutes || newTaskMinutes < 1}>Add</button>
        </form>
        {#if archivedTasks.length}
          <details><summary class="small">Archived ({archivedTasks.length})</summary>
            <ul class="rows">{#each archivedTasks as task (task.id)}<li><span class="title">{task.title}</span><span class="buttons"><button class="quiet-button" disabled={busy} on:click={() => archiveTask(task, false)}>Bring back</button></span></li>{/each}</ul>
          </details>
        {/if}
      {:else if !activeTasks.length}
        <p class="muted small">No tasks yet.</p>
      {/if}
    {/if}
  </section>
</div>

<style>
  .tasks-view { max-width: 720px; }
  .rows { list-style: none; margin: 4px 0; padding: 0; }
  .rows li { align-items: baseline; border-bottom: 1px solid var(--line); display: flex; flex-wrap: wrap; gap: 4px 10px; min-height: 40px; padding: 8px 0; }
  .rows li:last-child { border-bottom: 0; }
  .title { font-size: .95rem; overflow-wrap: anywhere; }
  .edit, .row { align-items: center; display: flex; flex: 1; flex-wrap: wrap; gap: 6px 8px; }
  .row { margin-top: 6px; }
  .grow { flex: 1 1 12em; min-width: 8em; }
  .chips { align-items: center; border: 0; display: flex; flex-basis: 100%; flex-wrap: wrap; gap: 4px 12px; margin: 0; padding: 0; }
  .chips legend { float: left; margin-right: 8px; padding: 0; }
  .chips label, .num { align-items: center; display: flex; font-size: .8rem; font-weight: 400; gap: 5px; }
  .num input { width: 4.6em; }
  .advanced { flex-basis: 100%; }
  .advanced summary { color: var(--muted); cursor: pointer; }
  .nums { display: flex; flex-wrap: wrap; gap: 6px 14px; margin: 6px 0; }
  .advanced textarea { width: 100%; }
  .buttons { display: flex; gap: 6px; margin-left: auto; }
  .link-button { background: none; border: 0; color: var(--muted); cursor: pointer; font-size: .78rem; min-height: 30px; padding: 0; text-decoration: underline; }
  .link-button:hover:not(:disabled), .link-button:focus-visible { background: none; color: var(--fg); outline: 0; }
  details summary { cursor: pointer; }
  .placeholder { background: var(--soft); height: 80px; opacity: .5; }
</style>
