<script lang="ts">
  import { getMacProfile, takeMacProfile } from './api';

  // Settings › Devices: the profile that puts the owner's Mac under device
  // management run by their own server, so its browsers keep the extension.
  // It says what that means before it offers anything.
  const command = '~/telemetry/bin/telemetryd manage-mac';
  let ready: boolean | null = null;
  let until = '';
  let understood = false;
  let taken = false;
  let busy = false;
  let copied = false;
  let error = '';

  async function load() {
    error = '';
    try {
      const state = await getMacProfile();
      ready = state.ready;
      until = state.expires_at ? new Date(state.expires_at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', hour12: false }) : '';
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'Could not ask the server.';
    }
  }

  // Asked only once the card is opened.
  function opened(event: Event) {
    if ((event.currentTarget as HTMLDetailsElement).open && ready === null) void load();
  }

  async function take() {
    busy = true;
    error = '';
    try {
      const link = document.createElement('a');
      link.href = URL.createObjectURL(new Blob([await takeMacProfile()], { type: 'application/x-apple-aspen-config' }));
      link.download = 'Telemetry.mobileconfig';
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 10_000);
      taken = true;
    } catch (cause) {
      error = cause instanceof Error ? cause.message : 'Could not get the profile.';
      await load();
    } finally {
      busy = false;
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

<details class="card managed" on:toggle={opened}>
  <summary>Advanced: keep the extension on a Mac</summary>
  <p>This puts your Mac under device management, run by this server. Companies use the same thing for work computers. Here it does one thing: the browser won't let you switch the Telemetry extension off or remove it.</p>
  <p><b>Know this first</b></p>
  <ul>
    <li>Whoever controls this server may look at, add and remove configuration profiles on that Mac. They may not lock or erase it, read files or install apps. But a profile can force another extension, redirect web traffic or make the Mac trust a new certificate, so a break-in here would matter more.</li>
    <li>It covers every account on that Mac.</li>
    <li>Only for your own Mac. Not one from work or school, not someone else's.</li>
    <li>The way out: on the Mac, System Settings → General → Device Management → Telemetry → Remove. It works without this server.</li>
  </ul>
  <p><a href="https://te.rime.cyou/setup.html#managed" target="_blank" rel="noopener">Read the full explanation first</a></p>
  {#if taken}
    <p role="status"><b>Downloaded.</b> The server no longer has it.</p>
    <ol>
      <li>Open the file on the Mac, with Tailscale on.</li>
      <li>System Settings → General → Device Management: double-click Telemetry, read it, click Install.</li>
      <li>Delete the downloaded file. It holds that Mac's private key.</li>
      <li>Quit the browser completely and open it again.</li>
    </ol>
  {:else if ready}
    <label class="check"><input type="checkbox" bind:checked={understood} /> This is my own Mac, and I understand what this does and how to undo it.</label>
    <button disabled={!understood || busy} on:click={take}>{busy ? 'Getting it…' : 'Take the profile'}</button>
    <p class="muted">For one Mac, once{until ? `, until ${until}` : ''}. Open this page on that Mac.</p>
  {:else if ready === false}
    <p>To set it up, run this on the server. It explains again and asks before it changes anything.</p>
    <pre>{command}</pre>
    <button class="quiet-button" on:click={copy}>{copied ? 'Copied' : 'Copy'}</button>
    <button class="quiet-button" on:click={load}>Check again</button>
  {/if}
  {#if error}<p class="error" role="alert">{error}</p>{/if}
</details>

<style>
  .managed { margin-top: 12px; }
  summary { cursor: pointer; }
  p, ul, ol { font-size: .85rem; margin: 8px 0; }
  ul, ol { padding-left: 20px; }
  li { margin: 4px 0; }
  .check { align-items: flex-start; display: flex; font-size: .85rem; gap: 8px; margin: 10px 0; }
  pre { background: var(--soft); font-size: .74rem; margin: 6px 0; overflow-x: auto; padding: 8px; }
  .muted { color: var(--muted); }
  .error { color: #e5484d; }
</style>
