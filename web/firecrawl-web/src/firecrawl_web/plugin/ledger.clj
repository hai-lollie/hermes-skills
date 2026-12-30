(ns firecrawl-web.plugin.ledger
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [firecrawl-web.logic.month :as month])
  (:import [java.io IOException]
           [java.nio.file FileAlreadyExistsException]
           [java.time Instant]))

(def ^:private calls-table
  "One row for each call; credits stay empty until the provider reports them."
  (str "create table if not exists calls ("
       "id integer primary key, at text not null, via text not null, command text not null, "
       "host text, country text, "
       "outcome text not null, credits_reserved integer not null, credits integer, "
       "tokens_returned integer, tokens_full integer, duration_ms integer);"))

(def ^:private balance-table
  "The last known balance, in one row, with the last call it already includes."
  (str "create table if not exists balance ("
       "id integer primary key check (id = 1), at text not null, "
       "remaining integer not null, last_call integer not null);"))

(def ^:private parallel-table
  "The pages the account may read at once, in one row."
  (str "create table if not exists parallel ("
       "id integer primary key check (id = 1), at text not null, most integer not null);"))

(def ^:private answer-within-ms 30000)

(defn- unavailable
  "The refusal for a ledger that cannot be used, because uncounted calls are not made."
  []
  (ex-info "The usage ledger cannot be used, so no paid call is made; is sqlite3 installed?"
           {:reason :ledger-unavailable}))

(defn- literal
  "A value as SQL text: a number, a quoted text or null."
  [value]
  (cond
    (nil? value) "null"
    (integer? value) (str value)
    :else (str "'" (str/replace (if (keyword? value) (name value) (str value)) "'" "''") "'")))

(defn- prepare-file!
  "Create the ledger's folder and file for the owner alone, when they are missing."
  [ledger]
  (when-not (fs/exists? ledger)
    (fs/create-dirs (fs/parent ledger) {:posix-file-permissions "rwx------"})
    (try
      (fs/create-file ledger {:posix-file-permissions "rw-------"})
      (catch FileAlreadyExistsException _ nil))))

(defn- answered!
  "Run SQL statements on the ledger and return the rows of the last question."
  [ledger statements]
  (try
    (prepare-file! ledger)
    (let [running (process/process {:cmd ["sqlite3" "-init" "/dev/null" "-batch" "-bail" "-json"
                                          "-cmd" ".timeout 20000" ledger]
                                    :in (str/join "\n" (list* calls-table balance-table parallel-table statements))
                                    :out :string
                                    :err :string})
          {:keys [exit out]} (deref running answer-within-ms nil)]
      (when-not (= 0 exit)
        (process/destroy-tree running)
        (throw (unavailable)))
      (when-not (str/blank? out)
        (json/read-str out :key-fn keyword)))
    (catch IOException _
      (throw (unavailable)))))

(defn- spent-in-month
  "SQL for the credits counted in the month of an instant."
  [{:keys [timezone]} at]
  (let [[from until] (month/bounds timezone at)]
    (str "(select coalesce(sum(coalesce(credits, credits_reserved)), 0) from calls"
         " where at >= " (literal from) " and at < " (literal until) ")")))

(defn month-total!
  "The credits counted in the month of an instant, open reservations included."
  [{:keys [ledger] :as budget} at]
  (:used (first (answered! ledger [(str "select " (spent-in-month budget at) " as used;")]))))

(defn calls-of-month!
  "Every call in the month of an instant, oldest first, with the credits counted for it."
  [{:keys [ledger timezone]} at]
  (let [[from until] (month/bounds timezone at)]
    (vec (answered! ledger
                    [(str "select at, command, host, country, outcome, coalesce(credits, credits_reserved) as credits,"
                          " tokens_returned, tokens_full from calls"
                          " where at >= " (literal from) " and at < " (literal until) " order by id;")]))))

(defn reserve!
  "Count a call at its highest cost and return its id, or refuse it past the limit."
  [{:keys [ledger max-credits-per-month] :as budget} {:keys [via command host country most-credits]} at]
  (let [spent (spent-in-month budget at)
        fields [(month/moment at) via command host country :reserved most-credits]
        [{:keys [added id used]}]
        (answered! ledger
                   ["begin immediate;"
                    (str "insert into calls (at, via, command, host, country, outcome, credits_reserved) select "
                         (str/join ", " (map literal fields))
                         (when max-credits-per-month
                           (str " where " spent " + " (literal most-credits) " <= " (literal max-credits-per-month)))
                         ";")
                    (str "select changes() as added, last_insert_rowid() as id, " spent " as used;")
                    "commit;"])]
    (when (zero? added)
      (throw (ex-info "The monthly credit limit is reached"
                      {:reason :monthly-limit :limit max-credits-per-month :used used :needed most-credits})))
    id))

(defn settle!
  "Complete a reserved call with its outcome; without known credits its reservation stays."
  [{:keys [ledger]} call-id {:keys [outcome credits tokens-returned tokens-full duration-ms]}]
  (answered! ledger
             [(str "update calls set outcome = " (literal outcome)
                   ", credits = " (literal credits)
                   ", tokens_returned = " (literal tokens-returned)
                   ", tokens_full = " (literal tokens-full)
                   ", duration_ms = " (literal duration-ms)
                   " where id = " (literal call-id) ";")]))

(defn note!
  "Note a call that cost nothing; a ledger that cannot be used does not stop it."
  [{:keys [ledger]} {:keys [via command host country]} {:keys [outcome tokens-returned tokens-full]} at]
  (try
    (answered! ledger
               [(str "insert into calls (credits_reserved, credits, at, via, command, host, country, outcome,"
                     " tokens_returned, tokens_full) values (0, 0, "
                     (str/join ", " (map literal [(month/moment at) via command host country outcome
                                                  tokens-returned tokens-full]))
                     ");")])
    (catch clojure.lang.ExceptionInfo _ nil)))

(defn remember-balance!
  "Keep the balance the provider gave, with the last call it already includes."
  [{:keys [ledger]} remaining at]
  (answered! ledger
             [(str "insert or replace into balance (id, at, remaining, last_call) values (1, "
                   (literal (month/moment at)) ", " (literal (long remaining))
                   ", (select coalesce(max(id), 0) from calls));")]))

(defn known-balance!
  "The balance of the last quarter of an hour less the credits booked since, if any."
  [{:keys [ledger]} ^Instant at]
  (:remaining (first (answered! ledger
                                [(str "select remaining - (select coalesce(sum(coalesce(credits, credits_reserved)), 0)"
                                      " from calls where id > last_call) as remaining from balance"
                                      " where at > " (literal (month/moment (.minusSeconds at 900))) ";")]))))

(defn remember-parallel!
  "Keep how many pages the account may read at once."
  [{:keys [ledger]} most at]
  (answered! ledger [(str "insert or replace into parallel (id, at, most) values (1, "
                          (literal (month/moment at)) ", " (literal most) ");")]))

(defn known-parallel!
  "How many pages the account may read at once, when that was asked within a day."
  [{:keys [ledger]} ^Instant at]
  (:most (first (answered! ledger [(str "select most from parallel where at > "
                                        (literal (month/moment (.minusSeconds at 86400))) ";")]))))
