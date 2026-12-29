(ns package-tracker.tracker-files-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [package-tracker.plugin.tracking-store :as store]
            [package-tracker.workspace :as workspace])
  (:import [java.nio.file Files LinkOption]
           [java.nio.file.attribute PosixFilePermissions]))

(use-fixtures :once workspace/delete-workspaces-fixture)

(defn- permissions
  "A file's permissions, such as rw-------."
  [path]
  (PosixFilePermissions/toString (Files/getPosixFilePermissions (.toPath (io/file path)) (make-array LinkOption 0))))

(defn- refusal
  "The reason a refused call carries, or what it returned."
  [work]
  (try {:returned (work)}
       (catch clojure.lang.ExceptionInfo refused (:reason (ex-data refused)))))

(deftest the-lookup-log-keeps-its-text-keys-and-stays-private-test
  (let [log-file (str (workspace/workspace! "package-tracker-log") "/private/lookups.json")
        log {"order:example market:1001/A" {"note" "Página é a única fonte" "eta" nil
                                            "tracking_url" "https://market.example/1001"}}]
    (is (= {} (store/read-lookups! log-file)))
    (store/save-lookups! log-file log)
    (is (= log (store/read-lookups! log-file)))
    (is (= "rw-------" (permissions log-file)))
    (is (= ["lookups.json"] (vec (.list (.getParentFile (io/file log-file))))))
    (testing "a person can read accents and links in it"
      (is (str/includes? (slurp log-file) "Página é a única fonte"))
      (is (str/includes? (slurp log-file) "https://market.example/1001")))))

(deftest a-damaged-lookup-log-is-refused-and-left-alone-test
  (let [log-file (str (workspace/workspace! "package-tracker-log") "/lookups.json")]
    (doseq [damaged ["{\"order:" "[]" "" "null" "{} trailing" "{} {}" "{\"tracking:A\": []}"
                     "{\"tracking:A\": {}, \"tracking:B\": \"found\"}"]]
      (spit log-file damaged)
      (is (= :invalid-lookup-log (refusal #(store/read-lookups! log-file))) damaged)
      (is (= damaged (slurp log-file))))))

(deftest a-damaged-state-is-refused-and-left-alone-test
  (let [state-file (str (workspace/workspace! "package-tracker-state") "/tracking.edn")]
    (is (= {} (store/read-state! state-file)))
    (doseq [damaged ["" "{:version 1" "[]" "nil" "(1)" "{:version 1} trailing" "{:version 1} {:version 1}"
                     "{:shipments []}" "{:pending []}" "{:shipments {\"tracking:A\" []}}" "{:pending {\"tracking:A\" 1}}"]]
      (spit state-file damaged)
      (is (= :invalid-state (refusal #(store/read-state! state-file))) damaged)
      (is (= damaged (slurp state-file))))
    (testing "a state without reminders or shipments is whole, also when they are saved as nil"
      (doseq [state [{:version 1} {:version 1 :shipments {} :pending nil} {:version 1 :shipments nil}]]
        (spit state-file (str (pr-str state) "\n"))
        (is (= state (store/read-state! state-file)))))))

(deftest a-refused-file-is-named-by-its-setting-test
  (let [directory (workspace/workspace! "package-tracker-state")
        fields (fn [path read!]
                 (try (read! path)
                      (catch clojure.lang.ExceptionInfo refused (mapv first (:problems (ex-data refused))))))
        damaged-file (str directory "/damaged")]
    (spit damaged-file "[]")
    (doseq [path [damaged-file directory]]
      (is (= [:state-file] (fields path store/read-state!)) path)
      (is (= [:lookup-log] (fields path store/read-lookups!)) path))))

(deftest the-state-becomes-and-stays-private-test
  (let [directory (workspace/workspace! "package-tracker-state")
        state-file (str directory "/tracking.edn")
        tempfile (str directory "/tracking.edn.tmp")]
    (spit state-file "{:version 1}")
    (Files/setPosixFilePermissions (.toPath (io/file state-file)) (PosixFilePermissions/fromString "rw-r--r--"))
    (testing "a temporary file left by an interrupted run is replaced"
      (spit tempfile "{:half")
      (store/save-state! state-file tempfile {:version 1 :shipments {}}))
    (is (= {:version 1 :shipments {}} (store/read-state! state-file)))
    (is (= "rw-------" (permissions state-file)))
    (is (= ["tracking.edn"] (vec (.list (io/file directory)))))))

(deftest one-writer-at-a-time-holds-the-state-lock-test
  (let [state-file (str (workspace/workspace! "package-tracker-lock") "/private/tracking.edn")]
    (testing "a second writer is refused once its wait is over"
      (is (= :tracker-busy
             (store/with-lock! state-file 1000
               #(deref (future (refusal (fn [] (store/with-lock! state-file 50 (constantly :written))))) 5000 :stuck)))))
    (testing "the lock is free again after the work, also when the work fails"
      (is (= :failed-work
             (refusal (fn [] (store/with-lock! state-file 50 #(throw (ex-info "failed" {:reason :failed-work})))))))
      (is (= :written (store/with-lock! state-file 50 (constantly :written)))))
    (testing "a waiting writer gets its turn"
      (let [holding (promise)
            holder (future (store/with-lock! state-file 1000 #(do (deliver holding true) (Thread/sleep 400) :first)))]
        (is (true? (deref holding 5000 :stuck)))
        (is (= :second (store/with-lock! state-file 5000 (constantly :second))))
        (is (= :first (deref holder 5000 :stuck)))))))
