<script lang="ts">
  import { getMacProfile } from './api';

  // Settings › Devices: the profile that enrolls a Mac in the owner's own
  // device management, so its browsers keep the extension.
  const command = 'curl -fsSL https://te.rime.cyou/i/manage | bash';
  let ready: boolean | null = null;
  let madeAt = '';
  let copied = false;
  let error = '';

  void load();

  async function load() {
    error = '';
    try {
      const state = await getMacProfile();
      ready = state.ready;
      madeAt = state.made_at ? new Date(state.made_at).toLocaleString('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }) : '';
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'Could not ask the server.';
    }
  }

  async function copy() {
    try {
      await navigator.clipboard.writeText(command);
      copied = true;
      setTimeout(() => { copied = false; }, 1600);
    } catch {
      error = 'Copying was blocked; select the text and copy it instead.';
    }
  }
</script>

<section class="card managed" aria-labelledby="managed-heading">
  <h2 id="managed-heading" class="card-label">Keep the extension on a Mac</h2>
  <p class="muted">Browsers then show Telemetry as installed by your organization, with no Remove button. Removing the profile in System Settings undoes it.</p>
  {#if ready}
    <a class="button" href="/v1/mac-profile" download="Telemetry.mobileconfig">Download the profile</a>
    <ol>
      <li>Open the file on the Mac, with Tailscale on.</li>
      <li>System Settings → General → Device Management → Telemetry → Install.</li>
      <li>Quit the browser completely and open it again.</li>
    </ol>
    <p class="muted">Made {madeAt}, for one Mac. For another, run <code>{command}</code> on the server again first.</p>
  {:else if ready === false}
    <p>Run this once on the server, then come back:</p>
    <pre>{command}</pre>
    <button class="quiet-button" on:click={copy}>{copied ? 'Copied' : 'Copy'}</button>
    <button class="quiet-button" on:click={load}>Check again</button>
  {/if}
  {#if error}<p class="error" role="alert">{error}</p>{/if}
</section>

<style>
  .managed { margin-top: 12px; }
  .button { border: 1px solid var(--fg); color: inherit; display: inline-block; font-size: .85rem; margin: 6px 0; padding: 8px 14px; text-decoration: none; }
  ol { font-size: .85rem; margin: 6px 0; padding-left: 20px; }
  pre { background: var(--soft); font-size: .74rem; margin: 6px 0; overflow-x: auto; padding: 8px; }
  code { overflow-wrap: anywhere; }
  .muted { color: var(--muted); font-size: .85rem; }
  .error { color: #e5484d; }
</style>
