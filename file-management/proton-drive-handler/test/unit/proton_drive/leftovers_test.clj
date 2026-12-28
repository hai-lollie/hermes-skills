(ns proton-drive.leftovers-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [proton-drive.logic.leftovers :as leftovers])
  (:import [java.time Instant]))

(def ^:private now (Instant/parse "2026-12-14T12:00:00.123Z"))

(def ^:private path "/srv/proton-drive/staging/snapshot123")

(defn- option
  "The value given after one flag of a job's arguments."
  [arguments flag]
  (second (drop-while #(not= flag %) arguments)))

(deftest a-leftover-plans-one-notice-now-and-one-retry-later-test
  (let [{:keys [retry-at jobs]} (leftovers/cleanup-jobs {:deliver "inbox" :after-minutes 60} "/opt/skill" now path)
        [notice retry] jobs]
    (is (= "2026-12-14T13:00:00Z" retry-at))
    (testing "both run once, at an exact time, and reach the same place"
      (is (= [["cron" "create" "2026-12-14T12:01:00Z"] ["cron" "create" "2026-12-14T13:00:00Z"]]
             (map #(vec (take 3 %)) jobs)))
      (is (= ["inbox" "inbox"] (map #(option % "--deliver") jobs)))
      (is (= ["on" "on"] (map #(option % "--catch-up") jobs))))
    (testing "the notice names the folder and the retry time, and has no folder to work in"
      (is (every? #(str/includes? (nth notice 3) %) [path "2026-12-14T13:00:00Z"]))
      (is (nil? (option notice "--workdir"))))
    (testing "the retry runs the clean-up command in the skill folder"
      (is (= "/opt/skill" (option retry "--workdir")))
      (is (str/includes? (nth retry 3)
                         (str "clojure -X:run :command :clean-up :leftover-path '\"" path "\"'"))))))

(deftest the-retry-delay-and-target-follow-the-settings-test
  (is (match? {:retry-at "2026-12-14T12:30:00Z"}
              (leftovers/cleanup-jobs {:deliver "discord" :after-minutes 30} "/opt/skill" now path)))
  (is (= ["discord" "discord"]
         (map #(option % "--deliver")
              (:jobs (leftovers/cleanup-jobs {:deliver "discord" :after-minutes 30} "/opt/skill" now path))))))

(deftest a-quote-in-the-folder-path-stays-inside-the-command-argument-test
  (let [{:keys [jobs]} (leftovers/cleanup-jobs {:deliver "inbox" :after-minutes 60} "/opt/skill" now
                                               "/srv/it's \"here\"/staging/snapshot1")]
    (is (str/includes? (nth (second jobs) 3)
                       ":leftover-path '\"/srv/it'\\''s \\\"here\\\"/staging/snapshot1\"'"))))

(deftest only-this-skills-own-snapshot-folders-may-be-cleaned-test
  (is (= {"/srv/proton-drive/staging/snapshot123" true
          "/tmp/proton-drive-snapshot456" true
          "/srv/proton-drive/staging" false
          "/srv/proton-drive/staging/transfer123" false
          "/srv/proton-drive/staging/snapshot" false
          "/srv/proton-drive/staging/snapshot12/more" false
          "/srv/photos/snapshot123" false
          "/srv/proton-drive-snapshot456" false
          "/srv/proton-drive/staging/../staging/snapshot123" false
          "staging/snapshot123" false}
         (into {} (map (juxt identity #(leftovers/snapshot-folder? "/tmp" %)))
               ["/srv/proton-drive/staging/snapshot123" "/tmp/proton-drive-snapshot456"
                "/srv/proton-drive/staging" "/srv/proton-drive/staging/transfer123"
                "/srv/proton-drive/staging/snapshot" "/srv/proton-drive/staging/snapshot12/more"
                "/srv/photos/snapshot123" "/srv/proton-drive-snapshot456"
                "/srv/proton-drive/staging/../staging/snapshot123" "staging/snapshot123"]))))
