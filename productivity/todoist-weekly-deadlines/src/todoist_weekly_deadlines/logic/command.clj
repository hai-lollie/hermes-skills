(ns todoist-weekly-deadlines.logic.command
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.account :as account]
            [todoist-weekly-deadlines.logic.calendar :as calendar]
            [todoist-weekly-deadlines.logic.card :as card]
            [todoist-weekly-deadlines.logic.query :as query]
            [todoist-weekly-deadlines.logic.settings :as settings]
            [todoist-weekly-deadlines.logic.task :as task]
            [todoist-weekly-deadlines.logic.top :as top]
            [todoist-weekly-deadlines.logic.week :as week])
  (:import [java.time Instant LocalDate ZoneId]))

(def explanations
  "Why a command may refuse, in words."
  {:unknown-command "No such command or option; `bb week help` lists them"
   :invalid-settings "These settings are missing, unusable or unknown; correct them in config.local.edn"
   :unreadable-settings "A settings file cannot be read; it must hold exactly one EDN map"
   :unreadable-input "The input is not exactly one JSON object"
   :unknown-plan "Todoist did not name a plan this skill knows (Free, Pro or Business)"
   :unknown-timezone "Todoist named no usable time zone; set :timezone in config.local.edn"
   :unreadable-tasks "The input lacks tasks, or holds something that is not a whole Todoist task"
   :day-changed "The tasks were read on another day; read them again"
   :unknown-strategy "There is no such strategy; `bb week strategies` lists them"
   :too-many-top-tasks "More top tasks were asked for than the settings allow"
   :unknown-current-task "Not exactly one open task has this id or these words in its title"})

(def ^:private usage
  (str "bb week check-config    Tell whether the settings are usable\n"
       "bb week strategies      The strategies that can find top tasks\n"
       "bb week account-query   The question that tells the Todoist plan and time zone\n"
       "bb week queries         The questions that read the tasks\n"
       "bb week card            The top tasks and this week's deadlines, as a card and as text\n\n"
       "queries and card take these options, which change this run only:\n"
       "  --strategies=NAME,NAME   Other strategies, in this order\n"
       "  --max=NUMBER             Fewer top tasks\n"
       "  --current=WORDS          The task at hand, by id or title, for related-to-last-done\n\n"
       "They read one JSON object from standard input. Answers are JSON, except for this help."))

(defn- option
  "One option of a command line as a setting and its value, or nil when it is none."
  [word]
  (let [[_ option-name value] (re-matches #"(?s)--(strategies|max|current)=(.*)" word)
        names (into [] (comp (map str/trim) (remove str/blank?) (map keyword)) (str/split (str value) #","))]
    (case option-name
      "strategies" (when (seq names) {:strategies names})
      "max" (when (re-matches #"[1-9]\d?" value) {:max (parse-long value)})
      "current" (if (str/blank? value) {} {:current (str/trim value)})
      nil)))

(defn request
  "The command a command line asks for, with its options."
  [[word & words]]
  (let [options (map option words)]
    (cond
      (contains? #{nil "help" "--help"} word) {:command :help}
      (and (contains? #{"queries" "card"} word) (every? some? options)) (into {:command (keyword word)} options)
      (and (contains? #{"check-config" "strategies" "account-query"} word) (empty? words)) {:command (keyword word)}
      :else {:refused :unknown-command})))

(defn- told
  "A task as the agent sees it."
  [^LocalDate today {:keys [day strategy] :as task}]
  (cond-> (assoc (select-keys task [:id :title :priority]) :when (calendar/shown today day))
    strategy (assoc :strategy (name strategy))))

(defn- chosen-strategies
  "The strategies of a request, or else the configured ones; or why they are refused."
  [settings strategies request]
  (let [by-name (into {} (map (juxt :name identity)) strategies)
        names (or (:strategies request) (get-in settings [:top :strategies]))
        unknown (remove by-name names)]
    (if (seq unknown)
      {:refused :unknown-strategy :strategies (mapv name unknown)}
      {:chosen (mapv by-name (distinct names))})))

(defn- needs-finished?
  "Tell whether one of these strategies looks at finished tasks."
  [chosen]
  (boolean (some #(contains? (:needs %) :finished-tasks) chosen)))

(defn- queries
  "The questions for this day and these strategies, each with the input it fills."
  [today chosen]
  {:today (str today)
   :calls (cond-> [(assoc query/open-tasks :into "tasks")]
            (needs-finished? chosen) (conj (assoc (query/finished-tasks today) :into "finished")))})

(defn- selection
  "The card, its text and its Inbox report for the tasks that were read."
  [settings account today chosen most {:keys [tasks unreadable]} finished current]
  (let [week-end (calendar/week-end today (:week-ends-on settings))
        context {:today today :settings settings :tasks tasks :finished finished :current current}
        selected {:today today
                  :week-end week-end
                  :max most
                  :top (top/top most (mapv (fn [{:keys [candidates] :as strategy}]
                                             [(:name strategy) (candidates context)])
                                           chosen))
                  :deadlines (week/deadlines today week-end tasks)}
        title (get-in settings [:card :title])]
    {:today (str today)
     :week-end (str week-end)
     :top (mapv #(told today %) (:top selected))
     :deadlines (mapv #(told today %) (:deadlines selected))
     :card (card/card title selected)
     :text (card/text selected)
     :report (assoc (card/report title selected) :feed (get-in settings [:inbox :feed]))
     :unreadable-dates (mapv :title (filter (comp (set unreadable) :id) tasks))
     :new-deadlines (account/how-to-write account (:deadline-marker settings))
     :skill-steer (:skill-steer settings)}))

(defn- with-tasks
  "Answer the card command once every task it needs has been read whole, today."
  [settings account today chosen request {:keys [tasks finished] :as input}]
  (let [most (or (:max request) (get-in settings [:top :max]))
        read-whole? (and (task/readable? tasks)
                         (task/readable? (if (needs-finished? chosen) finished (or finished []))))
        unread (delay (task/unread settings account tasks))
        found (delay (task/tasks settings account tasks))
        current (delay (some->> (:current request) (task/named (:tasks @found))))]
    (cond
      (> most (get-in settings [:top :max])) {:refused :too-many-top-tasks :max (get-in settings [:top :max])}
      (not read-whole?) {:refused :unreadable-tasks}
      (not= (str today) (:today input)) {:refused :day-changed}
      (seq @unread) {:unread (query/whole-task-queries @unread)}
      (and (:current request) (nil? @current)) {:refused :unknown-current-task}
      :else (selection settings account today chosen most @found (task/finished finished) @current))))

(defn- with-account
  "Answer a command that needs the Todoist account."
  [settings strategies ^Instant now {:keys [command] :as request} input]
  (let [{:keys [timezone] :as account} (account/account settings (:account input))
        {:keys [chosen] :as choice} (chosen-strategies settings strategies request)
        today (delay (.toLocalDate (.atZone now (ZoneId/of timezone))))]
    (cond
      (:refused account) account
      (:refused choice) choice
      (= :queries command) (queries @today chosen)
      :else (with-tasks settings account @today chosen request input))))

(defn answer
  "What a command answers at a moment, or why it refuses."
  [settings strategies now {:keys [command refused] :as request} input]
  (let [problems (delay (settings/problems settings (set (map :name strategies))))]
    (cond
      refused request
      (= :help command) {:help usage}
      (seq @problems) {:refused :invalid-settings :settings @problems}
      (= :check-config command) {:ready true}
      (= :account-query command) (query/account-query settings)
      (= :strategies command) {:configured (mapv name (get-in settings [:top :strategies]))
                               :strategies (mapv #(update (select-keys % [:name :about]) :name name) strategies)}
      :else (with-account settings strategies now request input))))
