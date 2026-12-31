(ns todoist-weekly-deadlines.logic.command
  (:require [clojure.string :as str]
            [todoist-weekly-deadlines.logic.account :as account]
            [todoist-weekly-deadlines.logic.calendar :as calendar]
            [todoist-weekly-deadlines.logic.card :as card]
            [todoist-weekly-deadlines.logic.query :as query]
            [todoist-weekly-deadlines.logic.selection :as selection]
            [todoist-weekly-deadlines.logic.settings :as settings]
            [todoist-weekly-deadlines.logic.task :as task])
  (:import [java.time Instant LocalDate ZoneId]))

(def explanations
  "Why a command may refuse, in words."
  {:unknown-command "No such command or option; `bb week help` lists them"
   :invalid-settings "These settings are missing, unusable or unknown; correct them in config.local.edn"
   :unreadable-settings "A settings file cannot be read; it must hold one EDN map"
   :unreadable-input "The input is not a JSON object"
   :unknown-plan "Todoist did not name a plan this skill knows (Free, Pro or Business)"
   :unknown-timezone "Todoist named no usable time zone; set :timezone in config.local.edn"
   :unreadable-tasks "The input holds something that is not a whole Todoist task"
   :no-focus-task "Pick at least one focus task from the offered ones"
   :too-many-focus-tasks "More focus tasks were picked than the settings allow"
   :repeated-focus-task "The same focus task was picked twice"
   :excluded-focus-task "A picked task has a label that keeps it off the card"
   :unknown-focus-task "A picked task is not among the tasks read from Todoist"})

(def ^:private usage
  (str "bb week check-config         Tell whether the settings are usable\n"
       "bb week account-query        The question that tells the Todoist plan and time zone\n"
       "bb week queries              The questions that find the tasks; reads {\"account\"}\n"
       "bb week review               This week's deadlines and the tasks to pick from; reads {\"account\", \"tasks\"}\n"
       "bb week card --focus=ID,ID   The card with the picked focus; reads the same as review\n\n"
       "Input is JSON on standard input, answers are JSON on standard output."))

(def ^:private plain-commands #{"check-config" "account-query" "queries" "review" "card"})

(defn- picked-ids
  "The ids named by a --focus= option."
  [option]
  (into [] (comp (map str/trim) (remove str/blank?)) (str/split (subs option (count "--focus=")) #",")))

(defn request
  "The command a command line asks for, with its picked focus."
  [[word & [option :as options]]]
  (cond
    (contains? #{nil "help" "--help"} word) {:command :help}
    (not (plain-commands word)) {:refused :unknown-command}
    (and (= "card" word) (empty? options)) {:command :card :focus []}
    (and (= "card" word) (= 1 (count options)) (str/starts-with? option "--focus=")) {:command :card
                                                                                    :focus (picked-ids option)}
    (seq options) {:refused :unknown-command}
    :else {:command (keyword word)}))

(defn- told
  "A task as the agent sees it."
  [^LocalDate today {:keys [day] :as task}]
  (-> (select-keys task [:id :title :priority :labels])
      (assoc :when (calendar/shown today day))))

(defn- review
  "This week's deadlines and the tasks a focus can be picked from."
  [{:keys [focus deadline-marker skill-steer]} account {:keys [today week-end tasks unreadable]}]
  (let [{:keys [offered left-out]} (selection/offer today (:most-offered focus) tasks)]
    {:today (str today)
     :week-end (str week-end)
     :deadlines (mapv #(told today %) (selection/deadlines today week-end tasks))
     :offered (mapv #(told today %) offered)
     :left-out left-out
     :max-focus (:max focus)
     :unreadable-dates unreadable
     :new-deadlines (account/how-to-write account deadline-marker)
     :skill-steer skill-steer}))

(defn- chosen-card
  "The card and its text for the picked focus, or why the pick is refused."
  [settings ids {:keys [today week-end tasks excluded unreadable]}]
  (let [{:keys [focus refused] :as picked} (selection/focus (get-in settings [:focus :max]) tasks excluded ids)
        selected {:today today :week-end week-end :focus focus :deadlines (selection/deadlines today week-end tasks)}]
    (if refused
      picked
      {:card (card/card (get-in settings [:card :title]) selected)
       :text (card/text selected)
       :unreadable-dates unreadable})))

(defn- with-tasks
  "Answer a command that needs tasks, once every one of them has been read whole."
  [settings account today {:keys [command focus]} answers]
  (let [unread (delay (task/unread settings account answers))]
    (cond
      (not (task/readable? answers)) {:refused :unreadable-tasks}
      (seq @unread) {:unread (query/whole-task-queries @unread)}
      :else (let [week (assoc (task/tasks settings account answers)
                              :today today :week-end (calendar/week-end today (:week-ends-on settings)))]
              (if (= :review command)
                (review settings account week)
                (chosen-card settings focus week))))))

(defn- with-account
  "Answer a command that needs the Todoist account."
  [settings ^Instant now {:keys [command] :as request} input]
  (let [{:keys [refused timezone] :as account} (account/account settings (:account input))]
    (if refused
      account
      (let [today (.toLocalDate (.atZone now (ZoneId/of timezone)))]
        (if (= :queries command)
          {:calls (query/queries settings account today)}
          (with-tasks settings account today request (:tasks input)))))))

(defn answer
  "What a command answers at a moment, or why it refuses."
  [settings now {:keys [command refused] :as request} input]
  (let [problems (delay (settings/problems settings))]
    (cond
      refused request
      (= :help command) {:help usage}
      (seq @problems) {:refused :invalid-settings :settings @problems}
      (= :check-config command) {:ready true}
      (= :account-query command) (query/account-query settings)
      :else (with-account settings now request input))))
