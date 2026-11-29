<script lang="ts">
  import { getPolicy, listHabits, listTasks, savePolicy, type EarnItem, type EarnRule, type EarnSettings, type Habit, type PolicyConfig, type Task } from './api';
  import { earnDefaults, earnInForce, earnLooser, habitGroups, itemName, normalizeEarn } from './earn';
  import { waitStart } from './lock';

  // Earned distractions: what must be done before any window opens, what
  // unlocks minutes, and the calm things of a dead day. The pomodoro numbers
  // are under Advanced; an empty field keeps the default. Asking less waits
  // for the next day, as every other rule does.
  let config: PolicyConfig | null = null;
  let current: EarnSettings | undefined;
  let draft: EarnSettings = { ...earnDefaults };
  let habits: Habit[] = [];
  let tasks: Task[] = [];
  let busy = false;
  let error = '';
  let notice = '';
  let confirmMessage = '';
  let addRequired = '';
  let newCalm = '';

  // Suggestions are only offered: a tap puts one in the form, and nothing is
  // kept until Save (owner rule 2026-11-29: the owner sets up their own).
  const calmSuggestions = ['Go outside', 'Stretch', 'Shower', 'Eat', 'Music', 'Rest'];

  void load();
  void listHabits().then(rows => { habits = rows.filter(habit => !habit.archived); }).catch(() => undefined);
  void listTasks().then(rows => { tasks = rows.filter(task => !task.archived); }).catch(() => undefined);

  async function load() {
    try {
      const policy = await getPolicy();
      config = policy?.config ?? { distractions: [], essentials: [] };
      current = earnInForce(config, new Date());
      draft = clone({ ...earnDefaults, ...(current ?? {}) });
      // A zero number means the default: the field shows it greyed instead.
      for (const field of fields) if (!draft[field.key]) (draft as Record<string, unknown>)[field.key] = null;
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'Unable to load the settings.';
    }
  }

  const clone = (value: EarnSettings): EarnSettings => JSON.parse(JSON.stringify(value));
  const encode = (item: EarnItem) => `${item.kind}:${item.id}`;
  const decode = (value: string): EarnItem | undefined => {
    const at = value.indexOf(':');
    const kind = value.slice(0, at);
    return at > 0 && (kind === 'habit' || kind === 'group' || kind === 'task') ? { kind, id: value.slice(at + 1) } : undefined;
  };

  $: groups = habitGroups(habits);
  $: options = [
    { label: 'Groups', items: groups.map(group => ({ kind: 'group', id: group }) as EarnItem) },
    { label: 'Habits', items: habits.map(habit => ({ kind: 'habit', id: String(habit.id) }) as EarnItem) },
    { label: 'Tasks', items: tasks.map(task => ({ kind: 'task', id: String(task.id) }) as EarnItem) }
  ].filter(group => group.items.length);
  $: name = (item: EarnItem) => itemName(item, habits, tasks);
  $: shown = normalizeEarn(draft);
  $: waiting = config?.earn_next && config.earn_next_from && Date.parse(config.earn_next_from) > Date.now() ? config.earn_next_from : '';

  function addRequiredItem() {
    const item = decode(addRequired);
    addRequired = '';
    if (!item || draft.required.some(other => encode(other) === encode(item))) return;
    draft.required = [...draft.required, item];
  }

  function addRule() {
    const first = options[0]?.items[0];
    if (!first) return;
    draft.rules = [...draft.rules, { item: first, minutes: shown.window_minutes, grayscale: true }];
  }

  function setRuleItem(index: number, value: string) {
    const item = decode(value);
    if (item) draft.rules = draft.rules.map((rule, at) => (at === index ? { ...rule, item } : rule));
  }

  $: groupSuggestions = groups.filter(group => !draft.rules.some(rule => rule.item.kind === 'group' && rule.item.id === group));
  $: calmLeft = calmSuggestions.filter(item => !draft.recovery.some(other => other.toLowerCase() === item.toLowerCase()));

  function suggestRule(group: string) {
    draft.rules = [...draft.rules, { item: { kind: 'group', id: group }, minutes: shown.window_minutes, grayscale: true, until: '11:00' }];
  }

  function addCalm() {
    const value = newCalm.trim();
    newCalm = '';
    if (value && !draft.recovery.some(item => item.toLowerCase() === value.toLowerCase())) draft.recovery = [...draft.recovery, value];
  }

  /** The settings as saved: empty numbers back to zero, so the server fills the default. */
  function cleaned(value: EarnSettings): EarnSettings {
    const numbers = Object.fromEntries(Object.entries(value).map(([key, field]) => [key, field === null || field === undefined || (typeof field === 'number' && !Number.isFinite(field)) ? 0 : field]));
    const rules: EarnRule[] = value.rules.map(rule => ({ ...rule, minutes: Math.max(1, Math.round(rule.minutes || 1)), until: rule.until || undefined }));
    return { ...value, ...numbers, rules } as EarnSettings;
  }

  function save() {
    error = '';
    notice = '';
    if (earnLooser(current, cleaned(draft))) {
      confirmMessage = 'This asks less than now, so it only starts when the next bedtime ends; until then it stays as it is. It is recorded as a loosening.';
      return;
    }
    void write();
  }

  async function write() {
    if (!config) return;
    busy = true;
    confirmMessage = '';
    try {
      const policy = await savePolicy({ ...config, earn: cleaned(draft) }, 'Earned distractions set in the panel');
      const from = policy.config.earn_next && policy.config.earn_next_from;
      notice = from ? `Saved. It starts at ${waitStart(from)}.` : 'Saved.';
      await load();
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'Saving failed.';
    } finally {
      busy = false;
    }
  }

  type Field = { key: 'work_minutes' | 'break_minutes' | 'long_break_minutes' | 'long_break_every' | 'free_minutes' | 'free_break_minutes' | 'wind_down_minutes' | 'window_minutes' | 'recovery_minutes'; label: string; unit: string };
  const fields: Field[] = [
    { key: 'work_minutes', label: 'Pomodoro', unit: 'min' },
    { key: 'break_minutes', label: 'Break', unit: 'min' },
    { key: 'long_break_minutes', label: 'Long break', unit: 'min' },
    { key: 'long_break_every', label: 'Long break every', unit: 'pomodoros' },
    { key: 'wind_down_minutes', label: 'Wind-down', unit: 'min' },
    { key: 'window_minutes', label: 'A window opens at most', unit: 'min' },
    { key: 'free_minutes', label: 'Free stretch', unit: 'min' },
    { key: 'free_break_minutes', label: 'Break after a window or free stretch', unit: 'min' },
    { key: 'recovery_minutes', label: 'A calm thing unlocks', unit: 'min' }
  ];
</script>

<section class="earn-settings" aria-label="When distractions open">
  {#if waiting}<p class="muted small">A looser change waits until {waitStart(waiting)}.</p>{/if}

  <form on:submit|preventDefault={save}>
    <label class="check"><input type="checkbox" bind:checked={draft.enabled} /> On</label>

    <fieldset>
      <legend>Before any window</legend>
      <ul class="chips">
        {#each draft.required as item, index (encode(item))}
          <li>{name(item)} <button type="button" class="x" aria-label="Remove {name(item)}" on:click={() => { draft.required = draft.required.filter((_, at) => at !== index); }}>×</button></li>
        {:else}
          <li class="muted small">Any one habit</li>
        {/each}
      </ul>
      {#if options.length}
        <select bind:value={addRequired} on:change={addRequiredItem} aria-label="Add a required item">
          <option value="">+ Add</option>
          {#each options as group}
            <optgroup label={group.label}>{#each group.items as item (encode(item))}<option value={encode(item)} disabled={draft.required.some(other => encode(other) === encode(item))}>{name(item)}</option>{/each}</optgroup>
          {/each}
        </select>
      {/if}
    </fieldset>

    <fieldset>
      <legend>Unlocks</legend>
      {#each draft.rules as rule, index}
        <div class="rule">
          <select value={encode(rule.item)} on:change={(event) => setRuleItem(index, event.currentTarget.value)} aria-label="Item">
            {#if !options.some(group => group.items.some(item => encode(item) === encode(rule.item)))}<option value={encode(rule.item)}>{name(rule.item)}</option>{/if}
            {#each options as group}
              <optgroup label={group.label}>{#each group.items as item (encode(item))}<option value={encode(item)}>{name(item)}</option>{/each}</optgroup>
            {/each}
          </select>
          <label>→ <input type="number" min="1" max="600" required bind:value={rule.minutes} aria-label="Minutes" /> min</label>
          <label><input type="checkbox" bind:checked={rule.grayscale} /> grayscale</label>
          <label>until <input type="time" bind:value={rule.until} aria-label="Until" /></label>
          <button type="button" class="x" aria-label="Remove this unlock" on:click={() => { draft.rules = draft.rules.filter((_, at) => at !== index); }}>×</button>
        </div>
      {/each}
      {#if options.length}<button type="button" class="quiet-button" on:click={addRule}>+ Unlock</button>{/if}
      {#if groupSuggestions.length}
        <ul class="chips" aria-label="Suggested unlocks">
          {#each groupSuggestions as group (group)}
            <li class="suggest"><button type="button" on:click={() => suggestRule(group)}>+ {group} → {shown.window_minutes} min grayscale until 11:00</button></li>
          {/each}
        </ul>
      {/if}
    </fieldset>

    <fieldset>
      <legend>Calm things for dead days</legend>
      <ul class="chips">
        {#each draft.recovery as item, index (item)}
          <li>{item} <button type="button" class="x" aria-label="Remove {item}" on:click={() => { draft.recovery = draft.recovery.filter((_, at) => at !== index); }}>×</button></li>
        {/each}
      </ul>
      {#if calmLeft.length}
        <ul class="chips" aria-label="Suggested calm things">
          {#each calmLeft as item (item)}
            <li class="suggest"><button type="button" on:click={() => { draft.recovery = [...draft.recovery, item]; }}>+ {item}</button></li>
          {/each}
        </ul>
      {/if}
      <div class="row">
        <input placeholder="New calm thing" maxlength="80" bind:value={newCalm} aria-label="New calm thing" on:keydown={(event) => { if (event.key === 'Enter') { event.preventDefault(); addCalm(); } }} />
        <button type="button" class="quiet-button" disabled={!newCalm.trim()} on:click={addCalm}>Add</button>
      </div>
    </fieldset>

    <details>
      <summary class="small">Advanced</summary>
      <div class="numbers">
        {#each fields as field}
          <label>{field.label} <input type="number" min="0" max="600" placeholder={String(shown[field.key])} bind:value={draft[field.key]} /> {field.unit}</label>
        {/each}
      </div>
    </details>

    <div class="row">
      <button disabled={busy || !config}>Save</button>
      <span class="muted small">Asking less starts after the next bedtime.</span>
    </div>
  </form>

  {#if confirmMessage}
    <div class="confirm" role="alertdialog" aria-label="Confirm change">
      <p>{confirmMessage} Save anyway?</p>
      <button disabled={busy} on:click={write}>Save anyway</button>
      <button class="quiet-button" disabled={busy} on:click={() => { confirmMessage = ''; }}>Cancel</button>
    </div>
  {/if}
  {#if error}<p class="error" role="alert">{error}</p>{/if}
  {#if notice}<p class="muted small" role="status">{notice}</p>{/if}
</section>

<style>
  p { margin: 4px 0; }
  form { display: grid; gap: 8px; }
  fieldset { border: 0; border-top: 1px solid var(--line); display: grid; gap: 6px; justify-items: start; margin: 0; padding: 6px 0 0; }
  legend { font-size: .75rem; font-weight: 700; padding: 0 6px 0 0; }
  label { align-items: center; display: flex; font-size: .82rem; font-weight: 400; gap: 6px; }
  input[type='number'] { width: 4.8em; }
  .check { font-size: .85rem; gap: 8px; }
  .chips { display: flex; flex-wrap: wrap; gap: 6px; list-style: none; margin: 0; padding: 0; }
  .chips li { align-items: center; border: 1px solid var(--line); display: inline-flex; font-size: .8rem; gap: 2px; padding: 0 0 0 8px; }
  .chips li.muted { border: 0; padding: 0; }
  .chips li.suggest { border-style: dashed; padding: 0; }
  .chips li.suggest button { background: none; border: 0; color: var(--muted); font-size: .8rem; min-height: 28px; padding: 0 8px; }
  .chips li.suggest button:hover, .chips li.suggest button:focus-visible { color: var(--fg); }
  .rule { align-items: center; display: flex; flex-wrap: wrap; gap: 6px 10px; }
  .x { background: none; border: 0; color: var(--muted); min-height: 28px; padding: 0 6px; }
  .x:hover:not(:disabled), .x:focus-visible { background: none; color: var(--fg); }
  details summary { color: var(--muted); cursor: pointer; }
  .numbers { display: flex; flex-wrap: wrap; gap: 6px 14px; margin-top: 6px; }
  .row { align-items: center; display: flex; flex-wrap: wrap; gap: 8px; }
  .confirm { align-items: center; border: 1px solid var(--fg); display: flex; flex-wrap: wrap; gap: 8px; margin-top: 8px; padding: 8px; }
  .confirm p { flex: 1 1 100%; font-size: .85rem; margin: 0; }
</style>
