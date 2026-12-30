(ns firecrawl-web.logic.passages
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [firecrawl-web.logic.markdown :as markdown]
            [firecrawl-web.logic.text :as text])
  (:import [java.net URLDecoder]
           [java.text Normalizer Normalizer$Form]))

(def ^:private small-words
  "English and Portuguese words that say little about a question."
  (set (str/split (str "a about an and any are as at be by can do does for from has have how i if in is it its many "
                       "much my of on or should that the there this to was what when where which who why "
                       "will with you your ao aos as com como da das de do dos e em eu na nas no nos o onde os "
                       "ou para pela pelo por "
                       "qual quais quando que quem se sem um uma")
                  #" ")))

(defn- words
  "The words of a text in lower case, without accents."
  [text]
  (-> (Normalizer/normalize (text/lower text) Normalizer$Form/NFD)
      (str/replace #"\p{M}" "")
      (->> (re-seq #"[\p{L}\p{N}]+"))))

(defn- singular
  "An English or Portuguese word without the usual ending of its plural."
  [word]
  (cond
    (re-find #"^.{2,}ies$" word) (str/replace word #"ies$" "y")
    (re-find #"^.{2,}[^su]s$" word) (str/replace word #"s$" "")
    :else word))

(defn- asked-words
  "The words a question is about, each under the form it is looked for in."
  [question]
  (let [all (distinct (words question))
        telling (remove small-words all)]
    (into (array-map) (map (juxt singular identity)) (reverse (if (seq telling) telling all)))))

(defn- with-section
  "A line with the number of the line its section starts at: a heading or a new page."
  [{:keys [section heading]} {:keys [level starts-page? line number] :as numbered}]
  (assoc numbered
         :section (if (or level starts-page?) number section)
         :heading (cond level line starts-page? nil :else heading)))

(defn- with-piece
  "A line with the number of the line its piece starts at, a long section having several."
  [{:keys [piece size]} {:keys [line number] :as numbered}]
  (if (or (<= 1200 size) (and (<= 800 size) (str/blank? line)))
    (assoc numbered :piece number :size (count line))
    (assoc numbered :piece piece :size (+ size (count line)))))

(defn- passage
  "The passage that some lines make up; nil when they say nothing."
  [lines]
  (let [[{:keys [number heading source]} :as filled] (drop-while #(or (:starts-page? %) (str/blank? (:line %))) lines)
        text (str/trimr (str/join "\n" (map :line filled)))]
    (when-not (str/blank? text)
      {:source source :heading heading :line number :text text})))

(defn- passages
  "A text as passages of a readable size."
  [text]
  (->> (markdown/lines text)
       (markdown/carried with-section {})
       (partition-by :section)
       (mapcat #(partition-by :piece (markdown/carried with-piece {:size 0} %)))
       (keep passage)))

(defn- counted
  "A passage with its length in words and how often each asked word stands in it."
  [asked {:keys [heading text] :as passage}]
  (let [found (map singular (words (str heading " " text)))]
    (assoc passage :length (count found) :counts (frequencies (filter asked found)))))

(defn- scorer
  "A function that scores passages: rare words count more, and long passages less."
  [passages]
  (let [total (count passages)
        usual-length (delay (/ (reduce + (map :length passages)) total))
        held-by (frequencies (mapcat (comp keys :counts) passages))]
    (fn [{:keys [length counts]}]
      (reduce + (map (fn [[word times]]
                       (* (Math/log (inc (/ total (held-by word))))
                          (/ times (+ times (/ length @usual-length)))))
                     counts)))))

(defn- fitting
  "The first passages that fit in some characters, the last one cut when it does not."
  [passages most-characters]
  (loop [chosen [] room most-characters [passage & others] passages]
    (if (and passage (or (empty? chosen) (<= 200 room)))
      (let [cut (update passage :text text/shortened room)]
        (recur (conj chosen cut) (- room (count (:text cut))) others))
      chosen)))

(defn- each-once
  "The passages, those with the same text only once."
  [passages]
  (sort-by :line (map first (vals (group-by :text passages)))))

(defn answering
  "The passages of a text that best match a question, and the asked words it never has."
  [text question most-characters]
  (let [asked (asked-words question)
        candidates (map (partial counted asked) (passages text))
        score (scorer candidates)
        scored (->> candidates
                    (filter (comp seq :counts))
                    each-once
                    (map #(assoc % :score (score %)))
                    (sort-by (comp - :score)))
        good-enough (some-> scored first :score (/ 2))
        held (into #{} (mapcat (comp keys :counts)) scored)
        missing (set/difference (set (keys asked)) held)]
    {:passages (mapv #(select-keys % [:source :heading :line :text])
                     (fitting (take-while #(<= good-enough (:score %)) scored) most-characters))
     :missing (into [] (comp (map singular) (filter missing) (distinct) (map asked)) (words question))}))

(defn asked-in
  "The words after the # of an address, which name what is wanted of its page, or nil."
  [address]
  (when-let [[_ part] (re-find #"#([^/!].*)$" address)]
    (let [wanted (str/trim (str/replace (URLDecoder/decode part "UTF-8") #"[^\p{L}\p{M}\p{N}]+" " "))]
      (when-not (str/blank? wanted)
        wanted))))

(defn of-page
  "A manual with every line blank but those of one page; nil when it lacks the page."
  [manual address]
  (let [lines (markdown/lines manual)
        kept (map (fn [{:keys [source line]}] (when (= address source) line)) lines)]
    (when (some some? kept)
      (str/join "\n" kept))))
