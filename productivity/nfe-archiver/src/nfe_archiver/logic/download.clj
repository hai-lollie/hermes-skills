(ns nfe-archiver.logic.download
  (:require [clojure.string :as str])
  (:import [java.net URI]))

(defn private-address?
  "Recognize local, private and unique-local download destinations."
  [address]
  (let [octets (.getAddress address)
        unique-local-v6? (and (= 16 (alength octets))
                              (= 0xfc (bit-and 0xfe (bit-and 0xff (aget octets 0)))))]
    (or unique-local-v6?
        (.isAnyLocalAddress address)
        (.isLoopbackAddress address)
        (.isLinkLocalAddress address)
        (.isSiteLocalAddress address)
        (.isMulticastAddress address))))

(defn- skip-html-space
  "Advance past HTML attribute whitespace without backtracking."
  [body index]
  (loop [current index]
    (if (and (< current (count body))
             (Character/isWhitespace (nth body current)))
      (recur (inc current))
      current)))

(defn- html-tag-end
  "Find a tag closing bracket outside quoted attribute values."
  [body start-index]
  (loop [index start-index quote-char nil]
    (when (< index (count body))
      (let [current (nth body index)]
        (cond
          quote-char (if (= current quote-char)
                       (recur (inc index) nil)
                       (recur (inc index) quote-char))
          (contains? #{\" \'} current) (recur (inc index) current)
          (= \> current) index
          :else (recur (inc index) nil))))))

(defn- iframe-pdf-link
  "Find the fiscal PDF iframe in an HTML response."
  [body]
  (let [flags (bit-or java.util.regex.Pattern/CASE_INSENSITIVE
                      java.util.regex.Pattern/UNICODE_CASE)
        iframe-pattern (java.util.regex.Pattern/compile "<iframe\\b" flags)
        source-pattern (java.util.regex.Pattern/compile "(?<=\\s)src" flags)
        iframe-matcher (.matcher iframe-pattern body)]
    (letfn [(quoted-source [tag]
              (let [source-matcher (.matcher source-pattern tag)
                    tag-length (count tag)]
                (loop []
                  (when (.find source-matcher)
                    (let [source-index (.start source-matcher)
                          equals-index (skip-html-space tag (+ source-index 3))]
                      (if (and (< equals-index tag-length) (= \= (nth tag equals-index)))
                        (let [quote-index (skip-html-space tag (inc equals-index))
                              quote-char (when (< quote-index tag-length) (nth tag quote-index))]
                          (if (contains? #{\" \'} quote-char)
                            (let [value-start (inc quote-index)
                                  value-end (str/index-of tag (str quote-char) value-start)]
                              (when value-end
                                (subs tag value-start value-end)))
                            (recur)))
                        (recur)))))))]
      (loop [from-index 0]
        (when (.find iframe-matcher from-index)
          (let [tag-start (.start iframe-matcher)]
            (when-let [tag-end (html-tag-end body tag-start)]
              (let [value (quoted-source (subs body tag-start tag-end))]
                (if (and value (str/includes? (str/lower-case value) "notaprintpdf"))
                  value
                  (recur (inc tag-end)))))))))))

(defn document-response
  "Classify one HTTP response and discover any embedded PDF link."
  [{:keys [url content-type body]}]
  (let [html-body (if (and (bytes? body) (str/includes? (str/lower-case (or content-type "")) "text/html"))
                    (String. body java.nio.charset.StandardCharsets/UTF_8)
                    body)]
    (if (and (bytes? body)
             (<= 5 (count body))
             (= "%PDF-" (String. body 0 5 java.nio.charset.StandardCharsets/UTF_8)))
      {:kind :pdf :bytes body}
      (if-let [pdf-link (when (str/includes? (str/lower-case (or content-type "")) "text/html")
                          (iframe-pdf-link html-body))]
        (let [decoded-link (-> pdf-link
                               (str/replace "&amp;" "&")
                               (str/replace #"&#0*38;" "&")
                               (str/replace #"(?i)&#x0*26;" "&")
                               (str/replace #"#.*$" ""))]
          {:kind :pdf-link :url (str (.resolve (URI. url) decoded-link))})
        {:kind :unsupported}))))
