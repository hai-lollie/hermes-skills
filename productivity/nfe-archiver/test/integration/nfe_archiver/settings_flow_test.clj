(ns nfe-archiver.settings-flow-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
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

(deftest archiving-without-a-named-mailbox-is-refused-test
  (let [public-mail (:mail (edn/read-string (slurp "config.edn")))
        refusal (fn [mail]
                  (let [config-path (config-files! {:mail public-mail
                                                    :runtime-dir (workspace/workspace! "nfe-runtime")} {:mail mail})]
                    (try (cli/main! {:command :archive :config config-path})
                         (catch clojure.lang.ExceptionInfo refused refused))))]
    (doseq [mail [{} {:providers nil} {:providers []}]
            :let [refused (refusal mail)]]
      (is (= {:reason :no-mail-providers :setting [:mail :providers]} (ex-data refused)) (pr-str mail))
      (is (re-find #":mail :providers .+ config\.local\.edn" (ex-message refused))))))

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
