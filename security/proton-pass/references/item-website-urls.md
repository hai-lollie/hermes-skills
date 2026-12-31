# Reading an item's website URLs

Use this to compare a login item with a sign-in origin before a fill, or to confirm that the user added an origin. It reads no secret and prints only the item's website URLs. The command line has no `:command` for it, so call `login-urls!` directly, from the skill directory (it loads `config.edn` there):

```bash
clojure -M -e '(require (quote [proton-pass.plugin.cli :as cli]) (quote [proton-pass.plugin.pass-cli :as p]) (quote [proton-pass.plugin.process :as pr]))
(let [s (cli/load-settings! "config.edn")
      c (p/pass-cli s {:run-command! (pr/command-runner! (:command s) (:timeout-ms s))
                       :read-secret! (pr/secret-reader! ["pass" "show"] (:timeout-ms s))})]
  (prn (p/login-urls! c {:vault "<vault>" :item "<login item>"} "<why the URLs are compared>")))
(shutdown-agents)'
```

The fill needs an exact origin match: an item saved for `https://example.com` does not cover `https://sso.example.com`. When the site signs in through an identity provider, read the provider's item, not the one named after the site.
