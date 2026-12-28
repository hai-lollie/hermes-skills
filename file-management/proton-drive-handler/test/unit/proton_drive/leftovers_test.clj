(ns proton-drive.leftovers-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [proton-drive.logic.leftovers :as leftovers])
  (:import [java.time Instant]))

(def ^:private now (Instant/parse "2026-12-14T12:00:00.123Z"))

(def ^:private path "/srv/proton-drive/staging/snapshot123")

(defn- option
  "The value given after one flag of a job's arguments."
  [arguments flag]
  (second (drop-while #(not= flag %) arguments)))

(def ^:private settings {:deliver "inbox" :after-minutes 60})

(deftest the-retry-runs-once-later-in-the-skill-folder-test
  (let [{:keys [retry-at job]} (leftovers/retry-job settings "/opt/skill" now path)]
    (is (= "2026-12-14T13:00:00Z" retry-at))
    (is (= ["cron" "create" "2026-12-14T13:00:00Z"] (vec (take 3 job))))
    (is (= ["inbox" "on" "/opt/skill"] (map #(option job %) ["--deliver" "--catch-up" "--workdir"])))
    (is (str/includes? (nth job 3) (str "clojure -X:run :command :clean-up :leftover-path '\"" path "\"'")))))

(deftest the-notice-goes-out-at-once-and-says-whether-a-retry-exists-test
  (let [with-retry (leftovers/notice-job settings now path "2026-12-14T13:00:00Z")
        without-retry (leftovers/notice-job settings now path nil)]
    (is (= ["cron" "create" "2026-12-14T12:01:00Z"] (vec (take 3 with-retry)) (vec (take 3 without-retry))))
    (is (= ["inbox" "on" nil] (map #(option with-retry %) ["--deliver" "--catch-up" "--workdir"])))
    (is (every? #(str/includes? (nth with-retry 3) %) [path "a retry is scheduled for 2026-12-14T13:00:00Z"]))
    (is (str/includes? (nth without-retry 3) path))
    (is (str/includes? (nth without-retry 3) "no retry could be scheduled"))
    (is (not (str/includes? (nth without-retry 3) "a retry is scheduled")))))

(deftest the-retry-delay-and-target-follow-the-settings-test
  (let [{:keys [retry-at job]} (leftovers/retry-job {:deliver "discord" :after-minutes 30} "/opt/skill" now path)]
    (is (= ["2026-12-14T12:30:00Z" "discord"] [retry-at (option job "--deliver")]))
    (is (= "discord" (option (leftovers/notice-job {:deliver "discord"} now path nil) "--deliver")))))

(deftest a-quote-in-the-folder-path-stays-inside-the-command-argument-test
  (is (str/includes? (-> (leftovers/retry-job settings "/opt/skill" now "/srv/it's \"here\"/staging/snapshot1")
                         :job
                         (nth 3))
                     ":leftover-path '\"/srv/it'\\''s \\\"here\\\"/staging/snapshot1\"'")))

(deftest a-path-with-control-characters-never-enters-a-prompt-test
  (is (= [true true false false false]
         (map leftovers/printable? [path "/srv/caf\u00e9 folder/staging/snapshot1" "/srv/a\nb/staging/snapshot1"
                                    "/srv/a\u202eb/staging/snapshot1" "/srv/a\u2028b/staging/snapshot1"]))))

(deftest the-temporary-folder-may-be-written-with-a-trailing-slash-test
  (is (true? (leftovers/snapshot-folder? "/tmp/" "/tmp/proton-drive-snapshot456"))))

(deftest only-paths-named-like-an-upload-snapshot-may-be-cleaned-test
  (is (= {"/srv/proton-drive/staging/snapshot123" true
          "/tmp/proton-drive-snapshot456" true
          "/srv/a\nb/staging/snapshot123" true
          "/srv/proton-drive/staging" false
          "/srv/proton-drive/staging/transfer123" false
          "/srv/proton-drive/staging/snapshot" false
          "/srv/proton-drive/staging/snapshot12/more" false
          "/srv/photos/snapshot123" false
          "/srv/proton-drive-snapshot456" false
          "/srv/proton-drive/staging/../staging/snapshot123" false
          "staging/snapshot123" false}
         (into {} (map (juxt identity #(leftovers/snapshot-folder? "/tmp" %)))
               ["/srv/a\nb/staging/snapshot123" "/srv/proton-drive/staging/snapshot123" "/tmp/proton-drive-snapshot456"
                "/srv/proton-drive/staging" "/srv/proton-drive/staging/transfer123"
                "/srv/proton-drive/staging/snapshot" "/srv/proton-drive/staging/snapshot12/more"
                "/srv/photos/snapshot123" "/srv/proton-drive-snapshot456"
                "/srv/proton-drive/staging/../staging/snapshot123" "staging/snapshot123"]))))
