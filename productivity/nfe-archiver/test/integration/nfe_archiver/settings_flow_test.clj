(ns nfe-archiver.settings-flow-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [nfe-archiver.plugin.cli :as cli]
            [nfe-archiver.workspace :as workspace])
  (:import [java.lang ProcessBuilder$Redirect]
           [java.util.concurrent TimeUnit]))

(def ^:private load-settings!
  "The command's own settings loader."
  (deref #'nfe-archiver.plugin.cli/load-settings!))

(defn- config-files!
  "Write a public config and its local override into a fresh folder; return the public path."
  [public-settings local-settings]
  (let [directory (workspace/workspace! "nfe-settings")
        config-path (str directory "/config.edn")]
    (spit config-path (pr-str public-settings))
    (spit (str directory "/config.local.edn") (pr-str local-settings))
    config-path))

(deftest the-mail-reader-config-is-found-beside-the-config-file-test
  (let [config-path (config-files! {:mail {:reader-config "../email-reader/config.edn"}} {})
        skills-folder (.getParent (.getParentFile (io/file config-path)))]
    (is (= (str skills-folder "/email-reader/config.edn")
           (get-in (load-settings! config-path) [:mail :reader-config])))))

(deftest a-local-nil-clears-a-public-section-test
  (let [config-path (config-files! {:naming {:issuer-names {"00000000000100" "ExampleIssuer"}}}
                                   {:naming nil})]
    (is (nil? (:naming (load-settings! config-path))))))

(deftest a-command-that-needs-a-mailbox-is-refused-before-it-saves-test
  (let [public-mail (:mail (edn/read-string (slurp "config.edn")))
        refusal (fn [command mail options]
                  (let [runtime (workspace/workspace! "nfe-runtime")
                        state-file (str runtime "/archive.edn")
                        config-path (config-files! {:mail public-mail :runtime-dir runtime :state-file state-file
                                                    :tempfile (str state-file ".tmp") :plan-file (str runtime "/pending.edn")}
                                                   {:mail mail})]
                    [(try (cli/main! (merge {:command command :config config-path :fiscal-id "1"} options))
                          (catch clojure.lang.ExceptionInfo refused refused))
                     (vec (.list (io/file runtime)))]))]
    (doseq [[command mail options] [[:archive {} {}]
                                    [:archive {:providers nil} {}]
                                    [:archive {:providers [:shop-mail]} {:mail-providers []}]
                                    [:deliver {:mark-read? true} {}]
                                    [:ack {:mark-read? true} {}]
                                    [:reminded {:mark-read? true} {}]]
            :let [[refused files] (refusal command mail options)]]
      (is (= {:reason :no-mail-providers :setting [:mail :providers]} (ex-data refused)) (pr-str command mail))
      (is (re-find #":mail :providers .+ config\.local\.edn" (str (ex-message refused))))
      (is (= [] files)))
    (testing "a command that reads no mail needs no mailbox"
      (is (= {:delivered 0 :browser-required 0 :pending 0 :archived 0}
             (first (refusal :deliver {} {:verified-at "2027-01-02T12:00:00Z"})))))))

(deftest runtime-paths-expand-the-hermes-home-of-the-environment-test
  (let [home (workspace/workspace! "nfe-home")
        config-path (config-files! {:runtime-dir "${HERMES_HOME}/nfe-archiver"} {})
        expression (str "(require 'nfe-archiver.plugin.cli)"
                        "(prn (:runtime-dir (#'nfe-archiver.plugin.cli/load-settings! " (pr-str config-path) ")))")
        builder (doto (ProcessBuilder. ["clojure" "-M" "-e" expression])
                  (.directory (io/file "."))
                  (.redirectError ProcessBuilder$Redirect/DISCARD))]
    (.put (.environment builder) "HERMES_HOME" home)
    (let [process (.start builder)
          completed (.waitFor process 120 TimeUnit/SECONDS)]
      (when-not completed (.destroyForcibly process))
      (is (true? completed))
      (is (= (pr-str (str home "/nfe-archiver"))
             (last (str/split-lines (slurp (.getInputStream process)))))))))
