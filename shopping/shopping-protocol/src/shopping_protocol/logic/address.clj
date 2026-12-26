(ns shopping-protocol.logic.address
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [shopping-protocol.logic.letter-case :as letter-case])
  (:import [java.text Normalizer Normalizer$Form]))

(def fields
  "The fields of a delivery address, in the order an address is usually written."
  [:street :number :complement :neighbourhood :city :state :postcode :country])

(def ^:private may-be-absent #{:neighbourhood :state :country})

(def ^:private cjk "\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\u30FC")

(def ^:private cjk-run (re-pattern (str "[" cjk "]+")))

(def ^:private word-pattern
  (re-pattern (str "\\d+[\\p{L}&&[^" cjk "]]*|[" cjk "]+|[\\p{L}&&[^" cjk "]]+|#")))

(def ^:private kanji-digits "一二三四五六七八九")

(def ^:private kanji-numeral
  (let [digit "([一二三四五六七八九]?)"]
    (re-pattern (str "(?:" digit "千)?(?:" digit "百)?(?:" digit "十)?" digit))))

(defn- code-points
  "The Unicode code points of a text, in order."
  [text]
  (seq (.toArray (.codePoints ^String text))))

(defn- ascii-digits
  "The text with every decimal digit of any script written as an ASCII digit."
  [text]
  (apply str (map #(if (Character/isDigit (int %)) (Character/digit (int %) 10) (Character/toString (int %)))
                  (code-points text))))

(defn- kanji-number
  "The value of a kanji numeral from 1 to 9999 such as 二千零一, or nil when it is not one."
  [numeral]
  (when-let [[_ thousands hundreds tens ones] (re-matches kanji-numeral (str/replace numeral #"(?<=[千百])零(?=.)" ""))]
    (let [digit #(inc (str/index-of kanji-digits %))
          place (fn [multiplier unit]
                  (cond (nil? multiplier) 0
                        (empty? multiplier) unit
                        :else (* unit (digit multiplier))))
          value (+ (place thousands 1000) (place hundreds 100) (place tens 10) (if (empty? ones) 0 (digit ones)))]
      (when (pos? value) value))))

(defn- japanese-numbers
  "Whole kanji numerals before 丁目, 番 or 号 as digits, those marks after a number as spaces."
  [text]
  (-> text
      (str/replace #"(?<![〇零一二三四五六七八九十百千万億])([一二三四五六七八九十百千][零一二三四五六七八九十百千]*)(?=丁目|番|号)"
                   #(str (or (kanji-number (second %)) (second %))))
      (str/replace #"(\d)(?:\s*-?\s*(?:chome|banchi|ban|go)\b|\s*(?:丁目|番地|番|号(?!室)))" "$1 ")))

(defn- plain-text
  "Lower-case text without accents or zero-width marks, ASCII digits, Japanese numbers read."
  [text]
  (-> (Normalizer/normalize (ascii-digits text) Normalizer$Form/NFKD)
      (str/replace #"[\p{M}\u200B\u200C\u200D\u2060\uFEFF&&[^\u3099\u309A]]" "")
      (Normalizer/normalize Normalizer$Form/NFC)
      letter-case/lower
      japanese-numbers))

(defn- address-tokens
  "An address's words and numbers in plain text; a run of Japanese characters is one word."
  [text]
  (vec (re-seq word-pattern (plain-text (str text)))))

(defn phrase-words
  "A full word, phrase or abbreviation as the words the address reader compares."
  [text]
  (address-tokens text))

(defn word-text?
  "True for text the address reader sees as words: a letter, a digit or the # unit sign."
  [value]
  (boolean (and (string? value) (seq (address-tokens value)))))

(defn field-text?
  "True for text with at least one letter or digit, so it can be found in a checkout's text."
  [value]
  (boolean (and (string? value) (some #(not= "#" %) (address-tokens value)))))

(defn- postcode-digits
  "The configured postcode as one run of digits when written in digit groups, else nil."
  [postcode]
  (let [groups (address-tokens postcode)]
    (when (and (seq groups) (every? #(re-matches #"\d+" %) groups))
      (apply str groups))))

(defn- joined-postcode
  "Join two neighbouring digit groups that together make the configured postcode."
  [tokens postcode]
  (reduce (fn [joined token]
            (if (and (seq joined) (= postcode (str (peek joined) token)))
              (conj (pop joined) postcode)
              (conj joined token)))
          [] tokens))

(defn- phrase-index
  "Each full word and abbreviation of a word map, as token texts, with the words it means."
  [word-sets]
  (reduce-kv (fn [index full-word variants]
               (let [meaning (address-tokens full-word)]
                 (reduce #(update %1 (address-tokens %2) (fnil conj #{}) meaning)
                         index (cons full-word variants))))
             {} word-sets))

(defn- phrases
  "Tokens grouped into the longest known phrases, each with the full words it may mean."
  [tokens index]
  (let [longest (reduce max 1 (map count (keys index)))]
    (loop [start 0 found []]
      (if (< start (count tokens))
        (let [end (or (first (filter #(contains? index (subvec tokens start %))
                                     (range (min (count tokens) (+ start longest)) start -1)))
                      (inc start))
              phrase (subvec tokens start end)]
          (recur end (conj found {:texts phrase :meanings (get index phrase #{})})))
        found))))

(defn- japanese-word?
  "True for a token that is a run of Japanese characters."
  [token]
  (boolean (re-matches cjk-run token)))

(def ^:private unit-words
  (set (map vector ["apartamento" "bloco" "torre" "conjunto" "quadra" "lote" "casa" "sala" "andar" "edificio"
                    "condominio" "apartment" "suite" "unit" "floor" "building" "room" "号室"])))

(defn- loose-phrase?
  "True for a complement phrase that may stand anywhere: a unit word, number or letter."
  [{:keys [texts meanings]}]
  (boolean (or (unit-words texts) (some unit-words meanings)
               (and (= 1 (count texts)) (re-matches #"\d.*|\p{L}" (first texts))))))

(defn- loose-runs
  "A complement part cut into runs: units, numbers and letters alone, names whole."
  [part-phrases]
  (remove empty? (reduce (fn [runs phrase]
                           (if (loose-phrase? phrase)
                             (conj runs [phrase] [])
                             (conj (pop runs) (conj (peek runs) phrase))))
                         [[]] part-phrases)))

(defn- field-runs
  "The runs of phrases a field needs on the page: one run, its parts, or each number alone."
  [field text postcode index]
  (let [phrases-of #(phrases (address-tokens %) index)]
    (case field
      :postcode (map vector (phrases (joined-postcode (address-tokens text) postcode) index))
      :number (map vector (phrases-of text))
      :complement (mapcat (comp loose-runs phrases-of) (str/split text #"[,;]"))
      (remove empty? [(phrases-of text)]))))

(defn- same-phrase?
  "True when a shown phrase is the wanted one: alike, same meaning, or holding its Japanese."
  [wanted shown]
  (let [[wanted-text] (:texts wanted)
        [shown-text] (:texts shown)]
    (or (= (:texts wanted) (:texts shown))
        (boolean (some (:meanings shown) (:meanings wanted)))
        (and (= 1 (count (:texts wanted)) (count (:texts shown))) (japanese-word? wanted-text)
             (str/includes? shown-text wanted-text)))))

(defn- run-found?
  "True when the run of wanted phrases is shown side by side, in order, anywhere."
  [shown-phrases run]
  (boolean (some (fn [start] (every? true? (map same-phrase? run (subvec shown-phrases start (+ start (count run))))))
                 (range (inc (- (count shown-phrases) (count run)))))))

(defn- field-found?
  "True when every run a field needs is shown side by side somewhere on the page."
  [runs shown-phrases]
  (boolean (and (seq runs) (every? #(run-found? shown-phrases %) runs))))

(defn- run-of?
  "True when the run of tokens appears, in order and side by side, among the field's tokens."
  [field-tokens run]
  (boolean (some #(= run (subvec field-tokens % (+ % (count run))))
                 (range (inc (- (count field-tokens) (count run)))))))

(defn- other-place?
  "True when shown words name a listed place other than the configured one, outside fields."
  [index configured shown-tokens part-of-a-field?]
  (let [own (get index configured #{})]
    (boolean (some (fn [{:keys [meanings] :as phrase}]
                     (and (seq meanings) (empty? (set/intersection meanings own)) (not (part-of-a-field? phrase))))
                   (phrases shown-tokens index)))))

(defn- state-index
  "States of the country's list, else of lists naming the state, plus others' full names."
  [{:keys [states countries]} state country]
  (let [country-index (phrase-index countries)
        own-country (get country-index country #{})
        of-country (filter #(seq (set/intersection own-country (get country-index (address-tokens (name (key %))) #{})))
                           states)
        chosen (if (seq of-country) (map val of-country) (filter #(contains? (phrase-index %) state) (vals states)))
        full-names (when (seq chosen) (map #(zipmap (keys %) (repeat [])) (vals states)))]
    (apply merge-with set/union {} (map phrase-index (concat chosen full-names)))))

(defn- part-of-a-field
  "A test for shown place names that are words of a configured street, city or other field."
  [words-index configured]
  (let [field-tokens (vals (dissoc configured :state :country))
        field-meanings (set (mapcat #(mapcat :meanings (phrases % words-index)) field-tokens))]
    (fn [{:keys [texts]}]
      (or (boolean (some #(run-of? % texts) field-tokens))
          (boolean (some field-meanings (get words-index texts)))))))

(defn- place-problem
  "Whether the shown text names another state or country than the configured one, else nil."
  [address-words configured field shown-tokens part-of-a-field?]
  (let [index (if (= :state field)
                (state-index address-words (configured :state) (configured :country))
                (phrase-index (:countries address-words)))]
    (when (other-place? index (configured field) shown-tokens part-of-a-field?) :different)))

(defn- field-problems
  "The problems of each field: a required one missing, or another state or country."
  [address-words address configured shown-tokens postcode]
  (let [words-index (phrase-index (:words address-words))
        shown-phrases {:postcode (phrases (joined-postcode shown-tokens postcode) words-index)
                       :other (phrases shown-tokens words-index)}
        part-of-a-field? (part-of-a-field words-index configured)]
    (for [field fields
          :let [text (get address field)
                page (shown-phrases (if (= :postcode field) :postcode :other))
                problem (cond
                          (nil? text) nil
                          (not (may-be-absent field))
                          (when-not (field-found? (field-runs field text postcode words-index) page) :missing)
                          (#{:state :country} field)
                          (place-problem address-words configured field shown-tokens part-of-a-field?))]
          :when problem]
      {:field field :problem problem})))

(defn address-check
  "Roughly compare a checkout's address text with a configured one, naming only fields."
  [address shown address-words]
  (let [configured (into {} (for [field fields :when (some? (get address field))]
                              [field (address-tokens (get address field))]))
        mismatches (field-problems address-words address configured (address-tokens shown)
                                   (postcode-digits (:postcode address)))]
    (if (empty? mismatches)
      {:same-address? true}
      {:same-address? false :mismatches (vec mismatches)})))
