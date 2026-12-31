(ns todoist-weekly-deadlines.logic.settings
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.calendar :as calendar]
            [todoist-weekly-deadlines.logic.query :as query]))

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

(defn- whole-number
  "A check for a whole number within two bounds, both included."
  [least most]
  #(and (int? %) (<= least % most)))

(def ^:private rules
  "Each setting with what makes it usable."
  [[[:timezone] #(or (nil? %) (calendar/time-zone? %))]
   [[:week-ends-on] #(contains? calendar/weekdays %)]
   [[:excluded-labels] texts?]
   [[:deadline-marker] #(and (string? %) (not= "" (query/marker-words %)))]
   [[:todoist :server] #(and (string? %) (re-matches #"[\w.-]+" %))]
   [[:todoist :filters] texts?]
   [[:focus :max] (whole-number 1 10)]
   [[:focus :days-ahead] (whole-number 0 29)]
   [[:focus :most-offered] (whole-number 1 200)]
   [[:card :title] #(and (filled-text? %) (<= (count %) 80))]
   [[:skill-steer] #(and (string? %) (str/starts-with? % "/") (not (str/includes? % "${")))]])

(defn- setting-paths
  "The path of every setting in a config, one level into its groups."
  [settings]
  (mapcat (fn [[setting value]]
            (if (map? value) (map #(vector setting %) (keys value)) [[setting]]))
          settings))

(defn problems
  "The paths of the settings that are missing, unusable or unknown."
  [settings]
  (let [known (set (map first rules))
        groups (set (map #(vec (butlast %)) known))]
    (into (vec (keep (fn [[path usable?]] (when-not (usable? (get-in settings path)) path)) rules))
          (remove #(or (known %) (groups %)))
          (setting-paths settings))))
