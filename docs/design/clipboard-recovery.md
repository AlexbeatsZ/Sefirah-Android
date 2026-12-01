# Android clipboard helper recovery

## Failure boundary

Network authentication and clipboard monitoring are independent. Android Q and later need the shell helper to observe background clipboard changes. A live foreground NetworkService and connected desktop peers do not prove that helper exists. On 2026-12-01 K70 retained its APatch grant and enabled preferences but reported Unavailable with no helper; toggling rootClipboard restored Ready without restarting the host. A user copy then arrived on Mac at 15:19:16 PST. The original launcher failure was no longer retained in logcat, so its exact cause is unknown.

Before 3.2.0.12, ClipboardWorkerSession exhausted its lifetime attempt budget after any failed launch, including transient startup failures, and allowed only two successful worker lifetimes in an unchanged feature session. A normal reconnect did not reset that mode. These policies could leave synchronization unavailable until an option toggle.

## Recovery policy

Keep the existing single-use token, shell UID/PID validation and credential drop before ART. The launcher uses a fixed output marker from inside the su command to distinguish confirmed authorization from failure to enter that command. Its private cache status file is removed before launch completion. Diagnostics contain stage names/exit codes, never su output, tokens, clipboard contents or private keys.

- Failure to create the su process is retryable: no authorization prompt was opened.
- Once the authorized shell ran, launcher failure, timeout or missing worker registration is retryable. Each attempt uses a fresh token. Tokens from finished, revoked or replaced attempts remain invalid.
- Unconfirmed/denied authorization and authorization timeout stop automatic attempts until the setting/feature mode changes. A missing bundled starter also stops retries and is reported separately.
- Keep one scheduled retry per current mode, with delays of 5, 15 and 45 seconds (four attempts total). Ordinary feature refreshes cannot bypass the deadline. Root worker death uses the same bounded policy.
- A registered worker that survives at least 60 seconds earns a fresh restart budget on death. Unrelated failures over days must not count as one rapid crash loop. Rapid repeated deaths still exhaust the budget.
- Disabling root/feature use cancels scheduled work and revokes pending registration. Old launch completions and death callbacks cannot affect a replacement owner. Existing ADB/Shizuku fallback remains available.

The root manager remains authoritative. Do not edit its grant database, bypass authorization, install a root resurrection daemon or change Doze/freezer policies for helper recovery. The su process remains bounded; there is no persistent root shell.

## Diagnostics and acceptance

Management status retains rootClipboardStatus and adds nullable rootClipboardFailure. Examples include su_process_unavailable, authorization_not_confirmed, authorization_timeout, launcher_exit_N, launcher_timeout, registration_timeout and worker_died. Ready clears the last failure. These identify the phase rather than inferring root revocation from every missing helper.

Run the features host unit tests for deadlines, retry exhaustion, successful recovery, denial, token revocation, opt-out, stale completions and stable-worker budget reset; run the network host tests for surrounding behavior. Build/sign using the existing release identity, update with adb install -r --user current, and verify device ID/public fingerprint/firstInstallTime/settings. On-device helper death acceptance must observe an automatically registered replacement with the same host PID and connected peers. Actual clipboard delivery still needs a real copy; API Ready alone is insufficient. Simulated helper death does not prove recovery from every boot-time root-manager failure.
