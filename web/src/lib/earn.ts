import type { EarnItem, EarnPlanItem, EarnRule, EarnSettings, EarnTask, GateNeed, Goal, Habit, Pomodoro, SessionInsights, Task, TaskKind } from './api';

// The words and numbers of earned distractions (docs/tasks-and-pomodoro.md).
// Progress is said as the work left to the next unlock, never as minutes of
// distraction per minute of work.

export const earnDefaults: EarnSettings = {
  enabled: false,
  work_minutes: 25,
  break_minutes: 5,
  long_break_minutes: 15,
  long_break_every: 4,
  free_minutes: 0,
  free_break_minutes: 0,
  wind_down_minutes: 2,
  window_minutes: 0,
  required: [],
  rules: [],
  recovery: [],
  recovery_minutes: 0
};

/** The settings with the zero fields filled in, as the server's Normalize does. */
export function normalizeEarn(raw: Partial<EarnSettings> | undefined | null): EarnSettings {
  const value = { ...earnDefaults, ...(raw ?? {}) };
  const positive = (n: unknown, fallback: number) => (typeof n === 'number' && Number.isFinite(n) && n > 0 ? n : fallback);
  const work = positive(value.work_minutes, 25);
  const pause = positive(value.break_minutes, 5);
  const windowMinutes = positive(value.window_minutes, Math.floor(work / 2));
  return {
    enabled: !!value.enabled,
    work_minutes: work,
    break_minutes: pause,
    long_break_minutes: positive(value.long_break_minutes, 15),
    long_break_every: positive(value.long_break_every, 4),
    free_minutes: positive(value.free_minutes, work),
    free_break_minutes: positive(value.free_break_minutes, pause),
    wind_down_minutes: positive(value.wind_down_minutes, 2),
    window_minutes: windowMinutes,
    required: value.required ?? [],
    rules: value.rules ?? [],
    recovery: value.recovery ?? [],
    recovery_minutes: positive(value.recovery_minutes, Math.floor(windowMinutes / 2))
  };
}

/** The settings in force now: a waiting looser one once its time has come. */
export function earnInForce(config: { earn?: EarnSettings; earn_next?: EarnSettings; earn_next_from?: string } | undefined, now = new Date()): EarnSettings | undefined {
  if (!config) return undefined;
  if (config.earn_next && config.earn_next_from && Date.parse(config.earn_next_from) <= now.getTime()) return config.earn_next;
  return config.earn;
}

const itemKey = (item: EarnItem) => `${item.kind}:${item.id}`;
const minutesOf = (clock: string | undefined) => (clock && /^\d\d:\d\d$/.test(clock) ? Number(clock.slice(0, 2)) * 60 + Number(clock.slice(3)) : Infinity);

/**
 * Whether a change asks less than now, so it waits for the next day and is
 * recorded as a loosening. The list is the contract's.
 */
export function earnLooser(currentRaw: Partial<EarnSettings> | undefined, nextRaw: Partial<EarnSettings>): boolean {
  if (!currentRaw?.enabled) return false;
  const current = normalizeEarn(currentRaw);
  const next = normalizeEarn(nextRaw);
  if (!next.enabled) return true;
  if (next.work_minutes < current.work_minutes) return true;
  if (next.free_minutes > current.free_minutes) return true;
  for (const key of ['break_minutes', 'long_break_minutes', 'wind_down_minutes', 'free_break_minutes'] as const) {
    if (next[key] < current[key]) return true;
  }
  if (next.long_break_every > current.long_break_every) return true;
  if (next.window_minutes > current.window_minutes || next.recovery_minutes > current.recovery_minutes) return true;
  const kept = new Set(next.required.map(itemKey));
  if (current.required.some(item => !kept.has(itemKey(item)))) return true;
  const before = new Map(current.rules.map(rule => [itemKey(rule.item), rule]));
  for (const rule of next.rules) {
    const old = before.get(itemKey(rule.item));
    if (!old) return true;
    if (rule.minutes > old.minutes) return true;
    if (old.grayscale && !rule.grayscale) return true;
    if (minutesOf(rule.until) > minutesOf(old.until)) return true;
  }
  const calm = new Set(current.recovery.map(item => item.trim().toLowerCase()));
  if (next.recovery.some(item => !calm.has(item.trim().toLowerCase()))) return true;
  return false;
}

/** "one more pomodoro → next unlock": the work left to the next level. */
export function nextUnlockText(task: Pick<EarnTask, 'done' | 'level' | 'next_level_in'>, workMinutes: number): string {
  if (task.done || task.level >= 3) return 'done for today';
  const left = Math.max(0, Math.ceil(task.next_level_in));
  const work = workMinutes > 0 ? workMinutes : 25;
  if (left <= Math.floor(work / 2)) return 'half a pomodoro → next unlock';
  const count = Math.ceil(left / work);
  return `${count === 1 ? 'one more pomodoro' : `${count} more pomodoros`} → next unlock`;
}

/** Minutes until a moment, rounded up, never below zero. */
export function minutesLeft(at: string | null | undefined, now: number): number {
  const end = at ? Date.parse(at) : NaN;
  if (!Number.isFinite(end)) return 0;
  return Math.max(0, Math.ceil((end - now) / 60_000));
}

/** "12 min", "1 h 5 min". */
export function formatMinutes(minutes: number): string {
  const value = Math.max(0, Math.round(minutes));
  if (value < 60) return `${value} min`;
  const hours = Math.floor(value / 60);
  const rest = value % 60;
  return rest ? `${hours} h ${rest} min` : `${hours} h`;
}

/** The name of an item, from the owner's habits and tasks; the group's own name. */
export function itemName(item: EarnItem, habits: Pick<Habit, 'id' | 'name'>[], tasks: Pick<Task, 'id' | 'title'>[]): string {
  if (item.kind === 'group') return item.id;
  if (item.kind === 'habit') return habits.find(habit => String(habit.id) === item.id)?.name ?? `Habit ${item.id}`;
  return tasks.find(task => String(task.id) === item.id)?.title ?? `Task ${item.id}`;
}

/** What the gate still waits for, in a line. */
export function gateText(needs: (GateNeed | string)[] | null | undefined, habits: Pick<Habit, 'id' | 'name'>[] = [], tasks: Pick<Task, 'id' | 'title'>[] = []): string {
  const names = (needs ?? [])
    .filter(need => typeof need === 'string' || !need.done)
    .map(need => (typeof need === 'string' ? need : need.name || itemName(need, habits, tasks)));
  return names.length ? names.join(', ') : 'any one habit';
}

/** The groups the owner gave their habits, each once, in first-seen order. */
export function habitGroups(habits: Pick<Habit, 'group' | 'archived'>[]): string[] {
  const seen: string[] = [];
  for (const habit of habits) {
    const group = habit.group?.trim();
    if (group && !habit.archived && !seen.includes(group)) seen.push(group);
  }
  return seen;
}

export const taskKinds: { kind: TaskKind; label: string }[] = [
  { kind: 'one_off', label: 'One-off' },
  { kind: 'repeating', label: 'Repeating' },
  { kind: 'progressing', label: 'Progressing' }
];

export function kindLabel(kind: TaskKind): string {
  return taskKinds.find(item => item.kind === kind)?.label ?? kind;
}

/** The goals a goal serves, by title, archived ones left out. */
export function servesText(goal: Pick<Goal, 'serves'>, goals: Goal[]): string {
  return (goal.serves ?? [])
    .map(id => goals.find(other => other.id === id && !other.archived)?.title)
    .filter(Boolean)
    .join(', ');
}

const weekdayOf = (day: string) => new Date(`${day}T12:00:00Z`).getUTCDay();
const step = 5;

/**
 * The slider's range for a task on a day. The minimum is offered only on a
 * dead day; on other days the lowest is halfway from the minimum to the
 * usual target, on a 5-minute step.
 */
export function planRange(task: Pick<Task, 'min_minutes' | 'max_minutes' | 'default_minutes'>, dead: boolean): { min: number; max: number } {
  const usual = Math.max(1, task.default_minutes || task.max_minutes || task.min_minutes || 25);
  const floor = Math.max(1, Math.min(task.min_minutes || usual, usual));
  const max = Math.max(usual, task.max_minutes || usual);
  if (dead) return { min: floor, max };
  const middle = Math.ceil((floor + usual) / 2 / step) * step;
  return { min: Math.min(usual, Math.max(floor, middle)), max };
}

/** A target kept inside the day's range. */
export function clampTarget(task: Pick<Task, 'min_minutes' | 'max_minutes' | 'default_minutes'>, minutes: number, dead: boolean): number {
  const range = planRange(task, dead);
  return Math.min(range.max, Math.max(range.min, Math.round(minutes)));
}

/**
 * A suggested plan when the server sent none: repeating tasks for the
 * weekday, progressing tasks and open one-off tasks, each at its usual
 * target (or the minimum on a dead day).
 */
export function suggestPlan(tasks: Task[], day: string, dead: boolean, doneOneOffs: number[] = []): EarnPlanItem[] {
  const weekday = weekdayOf(day);
  return tasks
    .filter(task => !task.archived)
    .filter(task => task.kind === 'progressing'
      || (task.kind === 'repeating' && (!task.weekdays?.length || task.weekdays.includes(weekday)))
      || (task.kind === 'one_off' && !doneOneOffs.includes(task.id)))
    .sort((a, b) => a.position - b.position || a.id - b.id)
    .map(task => ({ task_id: task.id, minutes: dead ? planRange(task, true).min : clampTarget(task, task.default_minutes, false) }));
}

/** The insight lines of a session, each a plain fact. */
export function insightLines(insights: SessionInsights | null | undefined): string[] {
  if (!insights) return [];
  const lines: string[] = [];
  const items = (insights.items ?? []).filter(item => item.minutes > 0).slice(0, 4);
  if (items.length) lines.push(items.map(item => `${item.name} ${formatMinutes(item.minutes)}`).join(' · '));
  if (typeof insights.target_share === 'number' && Number.isFinite(insights.target_share)) lines.push(`${Math.round(insights.target_share * 100)}% on the task's known places`);
  if (insights.covered_attempts) lines.push(`${insights.covered_attempts} distraction ${insights.covered_attempts === 1 ? 'attempt' : 'attempts'} covered`);
  if (insights.rabbit_hole && insights.rabbit_hole.minutes > 0) lines.push(`Rabbit hole? ${insights.rabbit_hole.name}, ${formatMinutes(insights.rabbit_hole.minutes)}`);
  return lines;
}

export const answerLabels: Record<string, string> = { yes: 'Yes', partly: 'Partly', no: 'No' };

/** A session in a short line: "Work · Japanese", "Window", "Free". */
export function sessionTitle(session: Pick<Pomodoro, 'kind' | 'task' | 'task_id'>, tasks: Pick<Task, 'id' | 'title'>[] = []): string {
  if (session.kind === 'window') return 'Window';
  if (session.kind === 'free') return 'Free';
  const title = session.task || tasks.find(task => task.id === session.task_id)?.title;
  return title ?? 'Work';
}

/** The minutes a session was open, from its start to its end (or now). */
export function sessionMinutes(session: Pick<Pomodoro, 'started_at' | 'ended_at'>, now: number): number {
  const start = Date.parse(session.started_at);
  const end = session.ended_at ? Date.parse(session.ended_at) : now;
  return Number.isFinite(start) && Number.isFinite(end) ? Math.max(0, Math.round((end - start) / 60_000)) : 0;
}

/** The day after a YYYY-MM-DD day. */
export function nextDay(day: string): string {
  const at = new Date(`${day}T12:00:00Z`);
  at.setUTCDate(at.getUTCDate() + 1);
  return at.toISOString().slice(0, 10);
}

/** A rule's line: "Morning routine → 12 min, grayscale, until 11:00". */
export function ruleLine(rule: EarnRule, habits: Pick<Habit, 'id' | 'name'>[], tasks: Pick<Task, 'id' | 'title'>[]): string {
  const parts = [`${itemName(rule.item, habits, tasks)} → ${formatMinutes(rule.minutes)}`];
  if (rule.grayscale) parts.push('grayscale');
  if (rule.until) parts.push(`until ${rule.until}`);
  return parts.join(', ');
}
