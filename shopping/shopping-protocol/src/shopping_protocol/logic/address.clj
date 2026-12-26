(ns shopping-protocol.logic.address
  (:require [clojure.set :as set]
            [clojure.string :as str])
  (:import [java.text Normalizer Normalizer$Form]))

(def fields
  "The fields of a delivery address, in the order an address is usually written."
  [:street :number :complement :neighbourhood :city :state :postcode :country])

(def ^:private may-be-absent #{:neighbourhood :state :country})

(def ^:private place-fields #{:neighbourhood :city :state})

(def ^:private place-suffixes #{"都" "道" "府" "県" "市" "区" "町" "村" "to" "do" "fu" "ken" "shi" "ku" "cho" "machi" "mura"})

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

(def ^:private numeral-types #{(int Character/LETTER_NUMBER) (int Character/OTHER_NUMBER)})

(defn- foreign-numeral?
  "True for a character that reads as a number but is not a decimal digit: Ⅳ, ④, ² or ㏣."
  [code-point]
  (let [character (Character/toString (int code-point))]
    (and (not (Character/isDigit (int code-point)))
         (or (contains? numeral-types (Character/getType (int code-point)))
             (boolean (re-find #"\d" (Normalizer/normalize character Normalizer$Form/NFKD)))))))

(defn- ascii-digits
  "The text with every decimal digit of any script written as an ASCII digit."
  [text]
  (apply str (map #(if (Character/isDigit (int %)) (Character/digit (int %) 10) (Character/toString (int %)))
                  (code-points text))))

(defn- kanji-number
  "The value of a kanji numeral from 1 to 9999 such as 二千三百四十五, or nil when it is not one."
  [numeral]
  (when-let [[_ thousands hundreds tens ones] (re-matches kanji-numeral numeral)]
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
      (str/replace #"(?<![〇零一二三四五六七八九十百千万億])([一二三四五六七八九十百千]+)(?=丁目|番|号)"
                   #(str (or (kanji-number (second %)) (second %))))
      (str/replace #"(\d)(?:\s*-?\s*(?:chome|banchi|ban|go)\b|\s*(?:丁目|番地|番|号(?!室)))" "$1 ")))

(defn- plain-text
  "Lower-case text without accents or zero-width marks, ASCII digits, Japanese numbers read."
  [text]
  (-> (Normalizer/normalize (ascii-digits text) Normalizer$Form/NFKD)
      (str/replace #"[\p{M}\u200B\u200C\u200D\u2060\uFEFF&&[^\u3099\u309A]]" "")
      (Normalizer/normalize Normalizer$Form/NFC)
      str/lower-case
      japanese-numbers))

(defn- address-tokens
  "An address's words and numbers, Japanese per character; numbers and lone letters marked."
  [text]
  (vec (mapcat (fn [word]
                 (if (re-matches cjk-run word)
                   (let [characters (map #(Character/toString (int %)) (code-points word))]
                     (map #(hash-map :text % :mark? (= 1 (count characters))) characters))
                   [{:text word :mark? (boolean (re-matches #"\d.*|\p{L}" word))}]))
               (re-seq word-pattern (plain-text (str text))))))

(defn word-text?
  "True for text the address reader sees as words: a letter, a digit or the # unit sign."
  [value]
  (boolean (and (string? value) (seq (address-tokens value)))))

(defn field-text?
  "True for text with at least one letter or digit, so it can be found in a checkout's text."
  [value]
  (boolean (and (string? value) (some #(not= "#" (:text %)) (address-tokens value)))))

(defn- postcode-digits
  "The configured postcode as one run of digits when written in digit groups, else nil."
  [postcode]
  (let [groups (map :text (address-tokens postcode))]
    (when (and (seq groups) (every? #(re-matches #"\d+" %) groups))
      (apply str groups))))

(defn- joined-postcode
  "Join two neighbouring digit groups that together make the configured postcode."
  [tokens postcode]
  (reduce (fn [joined token]
            (if (and (seq joined) (= postcode (str (:text (peek joined)) (:text token))))
              (conj (pop joined) {:text postcode :mark? true})
              (conj joined token)))
          [] tokens))

(defn- phrase-index
  "Each full word and abbreviation of a word map, as token texts, with the words it means."
  [word-sets]
  (reduce-kv (fn [index full-word variants]
               (let [meaning (mapv :text (address-tokens full-word))]
                 (reduce #(update %1 (mapv :text (address-tokens %2)) (fnil conj #{}) meaning)
                         index (cons full-word variants))))
             {} word-sets))

(defn- field-index
  "The phrases a field is read with: all words, plus state or country names in their field."
  [{:keys [words states countries]} field]
  (merge-with set/union (phrase-index words)
              (case field
                :state (apply merge-with set/union (map phrase-index (vals states)))
                :country (phrase-index countries)
                {})))

(defn- phrases
  "Tokens grouped into the longest known phrases, each with the full words it may mean."
  [tokens index]
  (let [texts (mapv :text tokens)
        longest (reduce max 1 (map count (keys index)))]
    (loop [start 0 found []]
      (if (< start (count texts))
        (let [end (or (first (filter #(contains? index (subvec texts start %))
                                     (range (min (count texts) (+ start longest)) start -1)))
                      (inc start))
              phrase (subvec texts start end)]
          (recur end (conj found {:start start :end end :texts phrase :meanings (get index phrase #{})})))
        found))))

(defn- same-phrase?
  "True when two phrases are written alike or may mean the same full word."
  [a b]
  (or (= (:texts a) (:texts b)) (seq (set/intersection (:meanings a) (:meanings b)))))

(defn- suffix-dropped
  "For a place ending in a suffix such as 区 or -ku, the same place without it; else nil."
  [field tokens]
  (when (and (place-fields field) (< 1 (count tokens)) (place-suffixes (:text (peek tokens))))
    {:tokens (pop tokens) :suffix-dropped? true}))

(defn- occurrence
  "The first unclaimed run of shown phrases reading as the field form, as [start end]."
  [shown-tokens shown-phrases claimed index {:keys [tokens suffix-dropped?]}]
  (let [wanted (phrases tokens index)
        size (count wanted)]
    (first (for [at (range (inc (- (count shown-phrases) size)))
                 :let [run (subvec shown-phrases at (+ at size))
                       start (:start (first run))
                       end (:end (peek run))]
                 :when (and (every? identity (map same-phrase? run wanted))
                            (not-any? claimed (range start end))
                            (not (and suffix-dropped? (place-suffixes (:text (get shown-tokens end))))))]
             [start end]))))

(defn- field-span
  "Where a form of a configured field stands in the shown tokens, or nil when absent."
  [address-words shown-tokens claimed field {:keys [tokens] :as form}]
  (let [index (field-index address-words field)]
    (when (seq tokens)
      (occurrence shown-tokens (phrases shown-tokens index) claimed index form))))

(defn- field-spans
  "Find each field as written, longest first, then places without suffix; words count once."
  [address-words shown-tokens configured]
  (let [order (sort-by (fn [field] [(- (count (configured field))) (.indexOf ^java.util.List fields field)])
                       (keys configured))
        steps (concat (for [field order] [field {:tokens (configured field)}])
                      (for [field order
                            :let [form (suffix-dropped field (configured field))]
                            :when form]
                        [field form]))]
    (reduce (fn [{:keys [claimed spans] :as found} [field form]]
              (if-let [span (when-not (spans field) (field-span address-words shown-tokens claimed field form))]
                (-> found (assoc-in [:spans field] span) (update :claimed into (apply range span)))
                found))
            {:spans {} :claimed #{}}
            steps)))

(defn- other-place?
  "True when unclaimed shown words name another place of the configured place's list."
  [name-lists configured shown-tokens claimed]
  (let [index (apply merge-with set/union (filter #(contains? % configured) (map phrase-index name-lists)))
        own (get index configured)]
    (boolean (some (fn [{:keys [start end meanings]}]
                     (and (seq meanings) (empty? (set/intersection meanings own)) (not-any? claimed (range start end))))
                   (phrases shown-tokens index)))))

(defn- next-to?
  "True when two spans sit side by side among the claimed words and the shown marks."
  [significant [a-start a-end] [b-start b-end]]
  (let [rank (zipmap significant (range))]
    (or (= (inc (rank (dec a-end))) (rank b-start)) (= (inc (rank (dec b-end))) (rank a-start)))))

(defn- field-problems
  "The problems of each configured field: missing, another state or country, a moved number."
  [{:keys [states countries]} configured {:keys [spans claimed]} shown-tokens significant]
  (for [field fields
        :when (configured field)
        :let [problem (cond
                        (and (not (spans field)) (not (may-be-absent field))) :missing
                        (and (= :state field) (other-place? (vals states) (mapv :text (configured field))
                                                            shown-tokens claimed)) :different
                        (and (= :country field) (other-place? [countries] (mapv :text (configured field))
                                                              shown-tokens claimed)) :different
                        (and (= :number field) (spans :number) (spans :street)
                             (not (next-to? significant (spans :street) (spans :number)))) :moved)]
        :when problem]
    {:field field :problem problem}))

(defn address-check
  "Compare a checkout's address text with a configured address, naming fields, never values."
  [address shown address-words]
  (let [postcode (postcode-digits (:postcode address))
        shown-tokens (joined-postcode (address-tokens shown) postcode)
        configured (into {} (for [field fields :when (some? (get address field))]
                              [field (joined-postcode (address-tokens (get address field)) postcode)]))
        {:keys [claimed] :as found} (field-spans address-words shown-tokens configured)
        marks (keep-indexed (fn [at {:keys [text mark?]}] (when (and mark? (not (claimed at))) text)) shown-tokens)
        significant (sort (into claimed (keep-indexed (fn [at token] (when (:mark? token) at)) shown-tokens)))
        mismatches (concat (field-problems address-words configured found shown-tokens significant)
                           (when (some foreign-numeral? (code-points (str shown))) [{:problem :foreign-numeral}])
                           (when (some #(re-find #"^\d" %) marks) [{:problem :extra-number}])
                           (when (some #(not (re-find #"^\d" %)) marks) [{:problem :extra-letter}]))]
    (if (empty? mismatches)
      {:same-address? true}
      {:same-address? false :mismatches (vec mismatches)})))
