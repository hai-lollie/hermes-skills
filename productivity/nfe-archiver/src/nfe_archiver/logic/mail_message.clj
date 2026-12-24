(ns nfe-archiver.logic.mail-message
  (:require [clojure.string :as str]))

(defn- decode-html-url
  "Decode the HTML entities commonly found in email links."
  [url]
  (-> url
      (str/replace "&amp;" "&")
      (str/replace "&#x3D;" "=")
      (str/replace "&#61;" "=")
      (str/replace "&quot;" "")))

(defn- html-links
  "Read hyperlink destinations from an HTML email body."
  [html]
  (map second (re-seq #"(?i)href\s*=\s*[\"']([^\"']+)[\"']" (or html ""))))

(defn- trim-trailing-punctuation
  "Trim consecutive closing punctuation with a backward linear scan."
  [url]
  (loop [index (dec (count url))]
    (if (and (>= index 0) (contains? #{\) \. \, \;} (nth url index)))
      (recur (dec index))
      (subs url 0 (inc index)))))

(defn- plain-links
  "Read absolute links from a plain-text email body."
  [text]
  (map trim-trailing-punctuation
       (re-seq #"https?://[^\s<>\"']+" (or text ""))))

(defn- fiscal-link?
  "Keep secure links with direct Brazilian fiscal-document evidence."
  [url]
  (and (str/starts-with? url "https://")
       (not (re-find #"(?i)/publico/verificacao\.aspx|notadomilhao" url))
       (boolean (re-find #"(?i)nfe\.aspx|consultarecaptcha|doc\.view|notaprintpdf|\.pdf(?:$|\?)|nfe=|danfe" url))))

(defn fiscal-links
  "Return distinct fiscal-document links from one normalized email."
  [message]
  (->> (concat (html-links (:html message)) (plain-links (:text message)))
       (map decode-html-url)
       (filter fiscal-link?)
       distinct
       vec))

(defn body-text
  "The words of a mail body, plain and HTML alike, without markup."
  [{:keys [text html]}]
  (str text " " (str/replace (str html) #"(?is)<(style|script)\b.*?</\1>|<[^>]*>" " ")))

(defn fiscal-message
  "Keep the archive fields of one canonical message, never recipients or headers."
  [message]
  {:provider (:provider message)
   :envelope-id (:envelope-id message)
   :message-id (or (:message-id message)
                   (str (subs (str (:provider message)) 1) ":" (:envelope-id message)))
   :sent-at (:sent-at message)
   :from (:from message)
   :subject (:subject message)
   :text (:text message)
   :html (:html message)
   :parts (:parts message)})

(defn pdf-attachment?
  "True for an attached PDF, by its declared type or its file name."
  [{:keys [role mime filename]}]
  (and (= "attachment" role)
       (or (= "application/pdf" mime)
           (str/ends-with? (str/lower-case (str filename)) ".pdf"))))

(defn fiscal-candidate?
  "True when a message carries a PDF attachment or a fiscal-document link."
  [message]
  (boolean (or (some pdf-attachment? (:parts message))
               (seq (fiscal-links message)))))

(defn- quoted-term
  "Quote a search term as one phrase, refusing characters that would end the quoting."
  [term]
  (when (re-find #"[\"\\]" term)
    (throw (ex-info "A :mail :search-terms entry cannot hold quotes or backslashes"
                    {:reason :invalid-search-term})))
  (str "\"" term "\""))

(defn search-queries
  "The configured queries plus each search term in the sender, subject and body."
  [queries search-terms]
  (let [all-queries (vec (distinct (concat queries
                                           (for [term (remove str/blank? search-terms)
                                                 field ["from" "subject" "body"]]
                                             (str field ":" (quoted-term term))))))]
    (when (empty? all-queries)
      (throw (ex-info "Set :mail :queries or :search-terms; there is nothing to search"
                      {:reason :no-search-queries})))
    all-queries))

(def ^:private legal-words
  #{"ltda" "s" "sa" "eireli" "me" "epp" "mei" "comercio" "industria" "servicos" "distribuidora"
    "importacao" "exportacao"})

(def ^:private connectors
  #{"e" "de" "da" "do"})

(defn- name-slug
  "Shorten a printed or sender name to a few file-safe words."
  [printed-name]
  (when printed-name
    (let [brand (or (second (re-find #"\(([^()]+)\)\s*$" printed-name)) printed-name)
          words (-> (java.text.Normalizer/normalize brand java.text.Normalizer$Form/NFD)
                    (str/replace #"\p{M}" "")
                    str/lower-case
                    (->> (re-seq #"[a-z0-9]+")))
          distinctive (->> words
                           (take-while (complement legal-words))
                           (take 4)
                           reverse
                           (drop-while connectors)
                           reverse)
          chosen (if (seq distinctive) distinctive (take 3 words))]
      (when (seq chosen)
        (str/join "-" chosen)))))

(def ^:private billing-senders
  #"(?i)nfe|nota fiscal|fiscal flow|prefeitura")

(def ^:private shared-domains
  #{"acras" "bling" "linx" "olist" "amazonses" "outlook" "hotmail" "gmail" "yahoo" "terra" "prefeitura"})

(defn- sender-domain
  "The sender's own domain label, ignoring billing and free-mail hosts."
  [email]
  (when-let [host (second (str/split (or email "") #"@"))]
    (let [labels (->> (str/split (str/lower-case host) #"\.")
                      butlast
                      (remove #{"com" "net" "org" "gov" "sp"}))]
      (when-not (some shared-domains labels)
        (last labels)))))

(defn company-name
  "The issuer as a short file-name part: its printed name, else its own sender."
  [legal-name sender]
  (let [{sender-name :name email :email} (if (sequential? sender) (first sender) sender)
        display (name-slug sender-name)
        service (first (str/split (str display) #"-"))]
    (or (name-slug legal-name)
        (when-not (or (re-find billing-senders (or sender-name ""))
                      ;; a shared service signing its own mail, not a shop with a similar name
                      (and (shared-domains service)
                           (some #{service} (str/split (str email) #"[@.]"))))
          display)
        (name-slug (sender-domain email)))))

(defn name-fiscal-document
  "Apply a configured friendly name, else the issuer's own company name."
  [document message naming-rules]
  (let [subject (or (:subject message) "")
        subject-name (some (fn [{:keys [pattern] :as rule}]
                             (when (str/includes? subject pattern) (:name rule)))
                           (:subject-names naming-rules))]
    (assoc document :friendly-name
           (or (get-in naming-rules [:issuer-names (:issuer-id document)])
               subject-name
               (company-name (:legal-name document) (:from message))))))
