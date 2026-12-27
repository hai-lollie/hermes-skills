(ns proton-drive.cli-provider-flow-test
  (:require [proton-drive.fake-drive :as fake-drive]
            [proton-drive.plugin.cli :as cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private settings
  {:root "Invoices"
   :override false
   :effects-provider :drive-cli
   :drive-cli {:command "/nonexistent/proton-drive-for-tests" :credentials-store "pass" :remote-prefix "/my-files"
               :timeout-ms 1000}
   :sign-in {:provider :proton-pass :vault "Agent Vault" :item "Example Login"}})

(defn- local-invoice!
  "Write a three-byte local invoice into a fresh workspace."
  []
  (let [workspace (str (Files/createTempDirectory "proton-drive-provider" (make-array FileAttribute 0)))
        local-path (str workspace "/invoice.pdf")]
    (spit local-path "abc")
    {:local-path local-path}))

(defflow drive-cli-is-the-default-provider-flow
  {:init local-invoice!}
  (flow/flow "an upload goes through the Drive CLI when it is signed in"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with {}))
              outcome (flow/invoke #(cli/main! {:command :upload :settings settings
                                                :run-command! (fake-drive/fake-drive-runner! drive (atom []))
                                                :local-path local-path :remote-path "2026/invoice.pdf"}))]
             (match? {:outcome {:action :store :stored {:verified true :size 3}}
                      :stored {:type :file :content "abc"}}
                     {:outcome outcome :stored (get @drive "/my-files/Invoices/2026/invoice.pdf")})))

(defflow signed-out-drive-cli-falls-back-to-the-browser-plan-flow
  {:init local-invoice!}
  (flow/flow "an unavailable Drive CLI yields the browser plan with Proton Pass sign-in and says why"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with {}))
              outcome (flow/invoke #(cli/main! {:command :upload
                                                :settings (assoc-in settings [:drive-cli :credentials-store] "keychain")
                                                :run-command! (fake-drive/fake-drive-runner! drive (atom []))
                                                :local-path local-path :remote-path "2026/invoice.pdf"}))]
             (match? {:action :browser-required
                      :remote-path "Invoices/2026/invoice.pdf"
                      :fallback {:from :drive-cli :reason :drive-cli-unavailable}
                      :sign-in {:provider :proton-pass :vault "Agent Vault" :item "Example Login"}}
                     outcome)))

(defflow browser-provider-skips-the-drive-cli-flow
  {:init local-invoice!}
  (flow/flow "the browser provider never runs the Drive CLI"
             [local-path (flow/get-state :local-path)
              calls (flow/invoke #(atom []))
              outcome (flow/invoke #(cli/main! {:command :upload
                                                :settings (assoc settings :effects-provider :browser)
                                                :run-command! (fake-drive/fake-drive-runner!
                                                               (fake-drive/drive-with {}) calls)
                                                :local-path local-path :remote-path "2026/invoice.pdf"}))]
             (match? {:outcome {:action :browser-required
                                :sign-in {:provider :proton-pass :vault "Agent Vault" :item "Example Login"}}
                      :calls []}
                     {:outcome outcome :calls @calls})))

(defflow plan-never-touches-the-remote-drive-flow
  {:init local-invoice!}
  (flow/flow "plan stays a dry run even when the Drive CLI is the provider"
             [local-path (flow/get-state :local-path)
              calls (flow/invoke #(atom []))
              outcome (flow/invoke #(cli/main! {:command :plan :settings settings
                                                :run-command! (fake-drive/fake-drive-runner!
                                                               (fake-drive/drive-with {}) calls)
                                                :local-path local-path :remote-path "2026/invoice.pdf"}))]
             (match? {:outcome {:action :browser-required :remote-path "Invoices/2026/invoice.pdf"}
                      :calls []}
                     {:outcome outcome :calls @calls})))

(defflow browser-plan-names-proton-pass-without-explicit-sign-in-settings-flow
  {:init local-invoice!}
  (flow/flow "settings without a :sign-in map still name the default Proton Pass sign-in"
             [local-path (flow/get-state :local-path)
              outcome (flow/invoke #(cli/main! {:command :upload
                                                :settings {:root "Invoices" :effects-provider :browser}
                                                :local-path local-path :remote-path "2026/invoice.pdf"}))]
             (match? {:action :browser-required :sign-in {:provider :proton-pass}} outcome)))

(defflow drive-cli-is-the-default-when-settings-name-no-provider-flow
  {:init local-invoice!}
  (flow/flow "settings without a provider still upload through the Drive CLI with its standard options"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with {}))
              outcome (flow/invoke #(cli/main! {:command :upload
                                                :settings {:root "Invoices" :override false
                                                           :drive-cli {:command "/nonexistent/proton-drive-for-tests"}}
                                                :run-command! (fake-drive/fake-drive-runner! drive (atom []))
                                                :local-path local-path :remote-path "2026/invoice.pdf"}))]
             (match? {:outcome {:action :store :stored {:verified true}}
                      :stored {:type :file :content "abc"}}
                     {:outcome outcome :stored (get @drive "/my-files/Invoices/2026/invoice.pdf")})))

(defflow local-config-overrides-one-nested-drive-cli-option-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "proton-drive-merge" (make-array FileAttribute 0)))]
             (spit (str workspace "/config.edn")
                   (pr-str {:root "Invoices" :drive-cli {:command "proton-drive" :credentials-store "pass"
                                                         :remote-prefix "/my-files" :timeout-ms 600000}}))
             (spit (str workspace "/config.local.edn") (pr-str {:drive-cli {:timeout-ms 1000}}))
             {:config-path (str workspace "/config.edn")}))}
  (flow/flow "a nested local override keeps its public siblings"
             [config-path (flow/get-state :config-path)
              loaded (flow/invoke #(cli/load-settings! config-path))]
             (match? {:drive-cli {:command "proton-drive" :credentials-store "pass"
                                  :remote-prefix "/my-files" :timeout-ms 1000}}
                     loaded)))

(defflow settings-without-an-override-never-replace-a-remote-file-flow
  {:init local-invoice!}
  (flow/flow "an existing remote file with other content is left alone when :override is not set"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with {"/my-files/Invoices" {:type :folder}
                                                          "/my-files/Invoices/invoice.pdf" {:type :file
                                                                                            :content "older"}}))
              outcome (flow/invoke #(cli/main! {:command :upload
                                                :settings (dissoc settings :override)
                                                :run-command! (fake-drive/fake-drive-runner! drive (atom []))
                                                :local-path local-path :remote-path "invoice.pdf"}))]
             (match? {:outcome {:action :ignore :reason :override-disabled} :content "older"}
                     {:outcome outcome :content (get-in @drive ["/my-files/Invoices/invoice.pdf" :content])})))

(defflow only-a-browser-plan-carries-the-sign-in-flow
  {:init local-invoice!}
  (flow/flow "listings and stored uploads come back as they are, and a nil :sign-in switches the provider off"
             [local-path (flow/get-state :local-path)
              drive (flow/invoke #(fake-drive/drive-with {"/my-files/Invoices" {:type :folder}}))
              run! (flow/return (fn [request run-settings]
                                  (cli/main! (merge {:settings run-settings :local-path local-path
                                                     :remote-path "invoice.pdf"
                                                     :run-command! (fake-drive/fake-drive-runner! drive (atom []))}
                                                    request))))
              stored (flow/invoke #(run! {:command :upload} settings))
              listed (flow/invoke #(run! {:command :list :remote-path ""} settings))
              unsigned (flow/invoke #(run! {:command :upload}
                                           (assoc settings :effects-provider :browser :sign-in nil)))]
             (match? {:stored {:action :store} :listed [{:name "invoice.pdf" :type :file :size 3}]
                      :unsigned {:action :browser-required} :sign-ins [false false]}
                     {:stored stored :listed listed :unsigned unsigned
                      :sign-ins (mapv #(contains? % :sign-in) [stored unsigned])})))
