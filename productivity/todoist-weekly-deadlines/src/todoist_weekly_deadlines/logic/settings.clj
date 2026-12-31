(ns todoist-weekly-deadlines.logic.settings
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.calendar :as calendar]))

(defn merged
  "The public settings with the local ones laid over them, group by group."
  [public local]
  (merge-with (fn [shipped own]
                (if (and (map? shipped) (map? own)) (merge shipped own) own))
              public local))

(defn- filled-text?
  "Tell whether a value is text with something in it."
  [value]
  (and (string? value) (not (str/blank? value))))

(defn- texts?
  "Tell whether a value is a list of filled texts, which may be empty."
  [value]
  (and (vector? value) (every? filled-text? value)))

(defn- short-text
  "A check for filled text up to some characters, without spaces around it."
  [most]
  #(and (filled-text? %)
        (not (re-find #"^[\s\p{Z}]|[\s\p{Z}]$" %))
        (<= (.codePointCount ^String % 0 (count %)) most)))

(defn- whole-number
  "A check for a whole number within two bounds, both included."
  [least most]
  #(and (int? %) (<= least % most)))

(defn- strategy-list
  "A check for a list of known strategies, each once."
  [known]
  #(and (vector? %) (seq %) (every? known %) (apply distinct? %)))

(defn- rules
  "Each setting with what makes it usable."
  [strategies]
  [[[:timezone] #(or (nil? %) (calendar/time-zone? %))]
   [[:week-ends-on] #(contains? calendar/weekdays %)]
   [[:excluded-labels] texts?]
   [[:excluded-projects] texts?]
   [[:deadline-marker] filled-text?]
   [[:todoist :server] #(and (string? %) (re-matches #"[\w.-]+" %))]
   [[:top :max] (whole-number 1 10)]
   [[:top :days-ahead] (whole-number 0 90)]
   [[:top :strategies] (strategy-list strategies)]
   [[:quick-win :labels] texts?]
   [[:quick-win :most-minutes] (whole-number 1 480)]
   [[:card :title] (short-text 80)]
   [[:inbox :feed] (short-text 60)]
   [[:skill-steer] #(and (string? %) (str/starts-with? % "/") (not (str/includes? % "${")))]])

(defn- setting-paths
  "The path of every setting in a config, one level into its groups."
  [settings]
  (mapcat (fn [[setting value]]
            (if (and (map? value) (seq value)) (map #(vector setting %) (keys value)) [[setting]]))
          settings))

(defn problems
  "The paths of the settings that are missing, unusable or unknown."
  [settings strategies]
  (let [checks (rules strategies)
        known (set (map first checks))
        groups (set (map #(vec (butlast %)) known))]
    (into (vec (keep (fn [[path usable?]] (when-not (usable? (get-in settings path)) path)) checks))
          (remove #(or (known %) (groups %)))
          (setting-paths settings))))
