(ns shopping-protocol.cross-process-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is use-fixtures]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.plugin.ledger-store :as ledger-store])
  (:import [java.lang ProcessBuilder$Redirect]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.concurrent TimeUnit]))

(def ^:dynamic *workspace* nil)

(defn- delete-tree!
  "Delete a directory and everything below it."
  [root]
  (doseq [file (reverse (file-seq (io/file root)))]
    (io/delete-file file true)))

(use-fixtures :each
  (fn [test]
    (let [root (str (Files/createTempDirectory "shopping-protocol-processes" (make-array FileAttribute 0)))]
      (try
        (binding [*workspace* root] (test))
        (finally (delete-tree! root))))))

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

(defn- start-reservation!
  "Start a separate JVM on this classpath that reserves 200 BRL under the given purchase id."
  [config purchase-id]
  (-> (ProcessBuilder. ^java.util.List [(str (System/getProperty "java.home") "/bin/java")
                                        "-cp" (System/getProperty "java.class.path")
                                        "clojure.main" "-e" (reservation-code config purchase-id)])
      (.redirectError ProcessBuilder$Redirect/DISCARD)
      .start))

(defn- await-files!
  "Wait up to the given milliseconds until every file exists; true when they all do."
  [files timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop []
      (cond (every? #(.exists ^java.io.File %) files) true
            (< deadline (System/currentTimeMillis)) false
            :else (do (Thread/sleep 20) (recur))))))

(defn- outcome!
  "Wait for a child JVM and read the EDN map it printed; nil when it did not finish in time."
  [^Process process]
  (if (.waitFor process 60 TimeUnit/SECONDS)
    (some->> (str/split-lines (slurp (.getInputStream process)))
             (filter #(str/starts-with? % "{"))
             first
             edn/read-string)
    (do (.destroyForcibly process) nil)))

(deftest two-processes-racing-for-the-last-budget-reserve-it-once
  (let [config (install!)
        purchase-ids ["order-1" "order-2"]
        processes (mapv #(start-reservation! config %) purchase-ids)]
    (try
      (is (await-files! (map #(workspace-file (str "ready-" %)) purchase-ids) 60000))
      (spit (workspace-file "go") "")
      (let [verdicts (mapv (comp :verdict outcome!) processes)]
        (is (= [:over-cap :reserved] (sort verdicts)) (pr-str verdicts)))
      (is (match? [{:kind :reservation :amount 200.00M}]
                  (ledger-store/entries! (str (workspace-file "private/ledger.edn")))))
      (is (= ["ledger.edn" "ledger.edn.lock"] (sort (.list (workspace-file "private")))))
      (finally (run! #(.destroyForcibly ^Process %) processes)))))
