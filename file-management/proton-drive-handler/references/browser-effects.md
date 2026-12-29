# Proton Drive browser effects

Use these effects only through Hermes's managed browser when the Drive CLI is unavailable (`:fallback {:from :drive-cli ...}`) or `:effects-provider :browser` is configured. Never request or accept a password or two-factor code in chat.

## Authentication

- Open `https://drive.proton.me/`. Sign-in redirects to `https://account.proton.me`.
- Default: sign in with the `proton-pass` skill, using the plan's `:sign-in` item. Read the live DOM for each field, then run its `fill` command once per step (`:identifier`, `:password`, then `:one-time-code`) with `:page-origin "https://account.proton.me"`. Submit each step with a coordinate click and verify the navigation.
- Fallback: when Proton Pass is unavailable (`:session-unavailable`, `:credential-unavailable`), use a Hermes `browser_vault` item matching the live origin, including automatic two-factor entry, and say that the fallback was used.
- A CAPTCHA or human verification is the user's to solve. Stop if neither credential path is available.

## Browser effect mapping

- `list-files!`: open the folder and extract each visible filename and size.
- `ensure-folders!`: select each existing row and press Enter to open it; create absent folders with `New folder`.
- `remote-metadata!`: return existence and displayed size. If a checksum is needed and not displayed, use `download!` to obtain the remote bytes and compute SHA-256 locally.
- `store!`: attach the local file with CDP `DOM.setFileInputFiles` through Drive's first multi-file input. Rename afterward when the planned filename differs. Submit the rename dialog's own last `Rename` button.
- `download!`: select the file, invoke Download, save it to the requested local path, and return that path after confirming the download exists.

## Duplicate alert behavior

Compute the duplicate decision before invoking storage. `override false` ends as `ignore` and never accepts an overwrite prompt. `override true` requires local and remote SHA-256 values: matching content ends as `ignore`, different content may be stored, and an unavailable remote checksum ends as `needs-review`.

Only accept Drive's overwrite confirmation when the policy returned `store`. Never accept it from filename similarity alone. The live duplicate-upload dialog offers `Replace existing folder or file`, `Keep both`, and `Skip file`: choose `Skip file` for `override false`; choose replacement only for different checksum content under `override true`. If the alert appears during rename, cancel it instead.

Rehearse a change to this behavior with synthetic documents: existing content stays untouched under `override false`, equal checksums are skipped, and different content is replaced only under `override true`, after which the downloaded replacement must have the local file's SHA-256.

## Verification

After storage, verify the exact remote filename and size. A completed transfer is not proof of the final path or content. Rename if needed, verify again, and only then acknowledge success to the calling skill.
