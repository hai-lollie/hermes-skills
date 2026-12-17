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

(defn fiscal-candidate?
  "True when a message carries a PDF attachment or a fiscal-document link."
  [message]
  (boolean (or (some #(and (= "attachment" (:role %)) (= "application/pdf" (:mime %))) (:parts message))
               (seq (fiscal-links message)))))

(defn name-fiscal-document
  "Apply configured friendly names to one fiscal document."
  [document message naming-rules]
  (let [subject (or (:subject message) "")
        subject-name (some (fn [{:keys [pattern] :as rule}]
                             (when (str/includes? subject pattern) (:name rule)))
                           (:subject-names naming-rules))]
    (assoc document :friendly-name
           (or (get-in naming-rules [:issuer-names (:issuer-id document)])
               subject-name
               (str "NFe-" (subs (:fiscal-id document) 0 8))))))
