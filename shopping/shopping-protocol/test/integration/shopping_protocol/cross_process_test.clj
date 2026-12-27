(ns shopping-protocol.cross-process-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.plugin.ledger-store :as ledger-store])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.concurrent TimeUnit]))

(def ^:dynamic *workspace* nil)

(def ^:dynamic *children* nil)

(defn- stop-children!
  "Stop every child JVM still running and wait until each has exited."
  [children]
  (doseq [^Process child children]
    (.destroyForcibly child)
    (.waitFor child 10 TimeUnit/SECONDS)))

(defn- delete-tree!
  "Delete a directory and everything below it."
  [root]
  (doseq [file (reverse (file-seq (io/file root)))]
    (io/delete-file file true)))

(use-fixtures :each
  (fn [test]
    (let [root (str (Files/createTempDirectory "shopping-protocol-processes" (make-array FileAttribute 0)))
          children (atom [])]
      (try
        (binding [*workspace* root *children* children] (test))
        (finally
          (stop-children! @children)
          (delete-tree! root))))))

(def ^:private local-settings
  {:site-allowlist ["shop.example"]
   :credit-cards [{:ending "0000" :max-spend-month 300 :max-spend-currency "BRL"}]
   :delivery-addresses [{:label "Home" :street "Example Street" :number "12" :city "Sample City" :postcode "00000-000"}]
   :timezone "America/Sao_Paulo"})

(defn- workspace-file
  "A file in the test workspace."
  [file-name]
  (io/file *workspace* file-name))

(defn- install!
  "Write the public config with a workspace ledger and the local override; return the config path."
  []
  (let [ledger (str (workspace-file "private/ledger.edn"))]
    (spit (workspace-file "config.edn") (pr-str (assoc (edn/read-string (slurp "config.edn")) :ledger-file ledger)))
    (spit (workspace-file "config.local.edn") (pr-str local-settings))
    (str (workspace-file "config.edn"))))

(defn- reservation-code
  "Clojure for a child JVM: load the CLI, say it is ready, wait for the start signal, then reserve."
  [config purchase-id]
  (format (str "(require 'shopping-protocol.plugin.cli) (spit %s \"\")"
               " (while (not (.exists (java.io.File. %s))) (Thread/sleep 5))"
               " (shopping-protocol.plugin.cli/answer! %s '%s {}) nil")
          (pr-str (str (workspace-file (str "ready-" purchase-id))))
          (pr-str (str (workspace-file "go")))
          (pr-str config)
          (pr-str {:command :reserve-budget :purchase-id purchase-id :card-ending "0000" :amount 200
                   :currency "BRL" :site "shop.example"})))

(defn- start-child!
  "Start a JVM on this classpath running code, registered for cleanup before anything else runs."
  ([code] (start-child! code {}))
  ([code environment]
   (let [error-file (workspace-file (str "child-" (count @*children*) ".err"))
         builder (-> (ProcessBuilder. ^java.util.List [(str (System/getProperty "java.home") "/bin/java")
                                                       "-cp" (System/getProperty "java.class.path")
                                                       "clojure.main" "-e" code])
                     (.redirectError error-file))
         _ (.putAll (.environment builder) environment)
         child (.start builder)]
     (swap! *children* conj child)
     {:process child :error-file error-file})))

(defn- await-files!
  "Wait up to the given milliseconds until every file exists; true when they all do."
  [files timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop []
      (cond (every? #(.exists ^java.io.File %) files) true
            (< deadline (System/currentTimeMillis)) false
            :else (do (Thread/sleep 20) (recur))))))

(defn- error-tail
  "The last 2000 characters a child wrote to its error stream, for a failure message."
  [error-file]
  (let [text (if (.exists ^java.io.File error-file) (slurp error-file) "")]
    (subs text (max 0 (- (count text) 2000)))))

(defn- finish!
  "Wait up to a minute for a child; its exit code, or :timeout after stopping it, and its output."
  [{:keys [^Process process error-file]}]
  (if (.waitFor process 60 TimeUnit/SECONDS)
    {:exit (.exitValue process)
     :outcome (some->> (str/split-lines (slurp (.getInputStream process)))
                       (filter #(str/starts-with? % "{"))
                       first
                       edn/read-string)
     :errors (error-tail error-file)}
    (do (.destroyForcibly process)
        (.waitFor process 10 TimeUnit/SECONDS)
        {:exit :timeout :errors (error-tail error-file)})))

(deftest two-processes-racing-for-the-last-budget-reserve-it-once
  (let [config (install!)
        purchase-ids ["order-1" "order-2"]
        children (mapv #(start-child! (reservation-code config %)) purchase-ids)]
    (is (await-files! (map #(workspace-file (str "ready-" %)) purchase-ids) 60000))
    (spit (workspace-file "go") "")
    (let [finished (mapv finish! children)]
      (is (= [0 0] (mapv :exit finished)) (pr-str (map :errors finished)))
      (is (= [:over-cap :reserved] (sort (map (comp :verdict :outcome) finished)))))
    (is (match? [{:kind :reservation :amount 200.00M}]
                (ledger-store/entries! (str (workspace-file "private/ledger.edn")))))
    (is (= ["ledger.edn" "ledger.edn.lock"] (sort (.list (workspace-file "private")))))))

(def ^:private ledger-line
  {:at "2026-12-26T12:00:00-03:00" :card-ending "0000" :amount 10.00M :currency "BRL" :site "shop.example"})

(defn- ledger-change-code
  "Child JVM code adding a ledger line under the lock; with :release it holds until that file appears."
  [{:keys [ledger before inside release line]}]
  (format (str "(require 'shopping-protocol.plugin.ledger-store) (spit %s \"\")"
               " (prn (shopping-protocol.plugin.ledger-store/change! %s"
               " (fn [entries] (spit %s \"\")"
               " (while (and %s (not (.exists (java.io.File. %s)))) (Thread/sleep 10))"
               " {:outcome {:entries-seen (count entries)} :entries (conj entries '%s)})"
               " {:wait-ms 60000}))")
          (pr-str (str (workspace-file before))) (pr-str ledger) (pr-str (str (workspace-file inside)))
          (some? release) (pr-str (str (workspace-file (or release "none")))) (pr-str line)))

(deftest a-process-holding-the-ledger-lock-keeps-another-out-until-it-releases
  (let [ledger (str (workspace-file "private/ledger.edn"))
        holder (start-child! (ledger-change-code {:ledger ledger :before "holder-started" :inside "held"
                                                  :release "release" :line ledger-line}))]
    (is (await-files! [(workspace-file "held")] 60000) (error-tail (:error-file holder)))
    (let [waiter (start-child! (ledger-change-code {:ledger ledger :before "waiting" :inside "entered"
                                                    :line (assoc ledger-line :site "other.example")}))]
      (is (await-files! [(workspace-file "waiting")] 60000) (error-tail (:error-file waiter)))
      (Thread/sleep 1500)
      (is (not (.exists (workspace-file "entered"))) "the waiter entered while the holder held the lock")
      (spit (workspace-file "release") "")
      (let [finished (mapv finish! [holder waiter])]
        (is (= [0 0] (mapv :exit finished)) (pr-str (map :errors finished)))
        (is (= [{:entries-seen 0} {:entries-seen 1}] (mapv :outcome finished)))))
    (is (= [ledger-line (assoc ledger-line :site "other.example")] (ledger-store/entries! ledger)))
    (is (= ["ledger.edn" "ledger.edn.lock"] (sort (.list (workspace-file "private")))))))

(deftest a-holder-without-the-release-signal-never-writes-however-long-it-waits
  (let [ledger (str (workspace-file "private/ledger.edn"))
        {:keys [^Process process] :as holder}
        (start-child! (ledger-change-code {:ledger ledger :before "holder-started" :inside "held"
                                           :release "release" :line ledger-line}))]
    (is (await-files! [(workspace-file "held")] 60000) (error-tail (:error-file holder)))
    (is (not (re-find #"deadline|currentTimeMillis|nanoTime"
                      (ledger-change-code {:ledger ledger :before "b" :inside "i" :release "r" :line ledger-line}))))
    (Thread/sleep 500)
    (is (.isAlive process))
    (stop-children! [process])
    (is (not (.isAlive process)))
    (is (not= 0 (.exitValue process)))
    (is (= [] (ledger-store/entries! ledger)))))

(defn- sign-in-route-code
  "Child JVM code printing the sign-in route the CLI picks with its real pass-cli lookup."
  [config]
  (format "(require 'shopping-protocol.plugin.cli) (shopping-protocol.plugin.cli/answer! %s '%s {}) nil"
          (pr-str config) (pr-str {:command :sign-in-route})))

(deftest pass-cli-in-any-folder-on-the-path-makes-proton-pass-the-sign-in-route
  (let [config (install!)
        folder (fn [folder-name] (doto (workspace-file folder-name) .mkdirs))
        with-pass-cli (folder "with-pass-cli")
        without (folder "without-pass-cli")
        path-of #(str/join ":" (map str %))]
    (doto (io/file with-pass-cli "pass-cli")
      (spit "#!/bin/sh\nexit 127\n")
      (.setExecutable true))
    (is (match? {:exit 0 :outcome {:status :chosen :password-system :proton-pass}}
                (finish! (start-child! (sign-in-route-code config)
                                       {"PATH" (path-of [without with-pass-cli without])}))))
    (is (match? {:exit 0 :outcome {:status :chosen :password-system :hermes-vault}}
                (finish! (start-child! (sign-in-route-code config) {"PATH" (path-of [without])}))))))

(deftest a-child-still-running-is-stopped-and-awaited-before-the-workspace-goes
  (let [{:keys [^Process process]} (start-child! "(Thread/sleep 600000)")]
    (is (= [process] @*children*))
    (stop-children! @*children*)
    (is (not (.isAlive process)))))
