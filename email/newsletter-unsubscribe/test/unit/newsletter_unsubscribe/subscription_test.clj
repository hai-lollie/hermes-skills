(ns newsletter-unsubscribe.subscription-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [matcher-combinators.test :refer [match?]]
            [newsletter-unsubscribe.logic.subscription :as subscription]))

(def ^:private locales
  [{:locale "en-US"
    :unsubscribe-patterns ["(?i)\\bunsubscribe\\b"]}])

(deftest standard-header-supplies-an-https-unsubscribe-link-test
  (let [message {:headers {"list-unsubscribe" (str "<mailto:leave@example.com>, "
                                                   "<https://example.com/leave?id=42&amp;source=email>")}
                 :body "News updates"}]
    (is (match? {:url "https://example.com/leave?id=42&amp;source=email"
                 :source :list-unsubscribe}
                (subscription/from-message locales message)))))

(deftest localized-anchor-text-supplies-the-body-unsubscribe-link-test
  (let [message {:body (str "<a href=\"https://example.com/account\">Account</a>"
                            "<a href=\"https://example.com/sair?id=7&amp;origem=email\">Descadastrar</a>")}
        portuguese {:locale "pt-BR" :unsubscribe-patterns ["(?i)descadastrar"]}]
    (is (match? {:url "https://example.com/sair?id=7&origem=email" :source :body}
                (subscription/from-message [portuguese] message)))))

(deftest one-matching-wording-in-one-locale-is-enough-for-an-unsubscribe-anchor-test
  (is (match? {:url "https://example.com/leave" :source :body}
              (subscription/from-message
               [{:locale "en-US" :unsubscribe-patterns ["(?i)opt out" "(?i)unsubscribe"]}
                {:locale "pt-BR" :unsubscribe-patterns ["(?i)descadastrar"]}]
               {:body "<a href=\"https://example.com/leave\">Unsubscribe</a>"}))))

(deftest portuguese-no-longer-receive-wording-only-accepts-https-test
  (let [portuguese (edn/read-string (slurp "src/newsletter_unsubscribe/pt_br.edn"))
        body (fn [url]
               (str "<a href=\"" url "\">Não quer mais receber nossos emails?</a>"))]
    (is (match? {:url "https://example.com/leave" :source :body}
                (subscription/from-message [portuguese]
                                           {:body (body "https://example.com/leave")})))
    (is (nil? (subscription/from-message [portuguese]
                                         {:body (body "http://example.com/leave")})))))

(deftest unsafe-or-non-https-links-are-rejected-test
  (doseq [candidate ["http://example.com/leave"
                     "javascript:alert(1)"
                     "data:text/html,unsubscribe"]]
    (is (nil? (subscription/from-message
               locales
               {:headers {"list-unsubscribe" (str "<" candidate ">")}
                :body "Unsubscribe"}))
        candidate)))

(deftest plain-text-unsubscribe-link-is-extracted-near-localized-phrase-test
  (let [message {:body (str "Account: https://example.com/account\n"
                            "Unsubscribe: https://example.com/leave?id=plain&amp;source=email.")}]
    (is (match? {:url "https://example.com/leave?id=plain&source=email" :source :body}
                (subscription/from-message locales message)))))

(deftest html-attributes-never-become-plain-text-unsubscribe-links-test
  (doseq [body ["Unsubscribe <a href=\"https://example.com/account\">Account</a>"
                "Unsubscribe <a title=\"x > y\" href=\"https://example.com/account\">Account</a>"]]
    (is (nil? (subscription/from-message locales {:body body})))))

(deftest only-real-visible-anchor-href-attributes-are-actionable-test
  (doseq [body ["<a data-href=\"https://example.com/account\">Unsubscribe</a>"
                "<!-- <a href=\"https://example.com/account\">Unsubscribe</a> -->"]]
    (is (nil? (subscription/from-message locales {:body body})))))

(deftest plain-text-link-must-directly-follow-the-unsubscribe-label-test
  (doseq [body ["Unsubscribe unrelated terms https://example.com/account"
                "Unsubscribe Visit https://example.com/account"
                "<a href=\"mailto:leave@example.com\">Unsubscribe</a> https://example.com/account"]]
    (is (nil? (subscription/from-message locales {:body body}))))
  (is (match? {:url "https://example.com/u/123" :source :body}
              (subscription/from-message locales {:body "Unsubscribe: https://example.com/u/123"}))))

(deftest invalid-first-plain-text-candidate-does-not-hide-later-https-link-test
  (let [body "Unsubscribe: https:///invalid, https://example.com/secure"]
    (is (match? {:url "https://example.com/secure" :source :body}
                (subscription/from-message locales {:body body})))))

(deftest unrelated-anchor-does-not-hide-a-direct-text-unsubscribe-link-test
  (let [body (str "<p><a href=\"https://example.com\">Read online</a></p>"
                  "<p>Unsubscribe: https://example.com/leave</p>")]
    (is (match? {:url "https://example.com/leave" :source :body}
                (subscription/from-message locales {:body body})))))

(deftest only-an-unsafe-unsubscribe-anchor-blocks-the-direct-text-link-test
  (let [direct-text "<p>Unsubscribe: https://example.com/leave</p>"]
    (is (match? {:url "https://example.com/leave" :source :body}
                (subscription/from-message
                 locales
                 {:body (str "<a href=\"mailto:help@example.com\">Contact us</a>" direct-text)})))
    (is (nil? (subscription/from-message
               locales
               {:body (str "<a href=\"mailto:leave@example.com\">Unsubscribe</a>" direct-text)})))))

(deftest direct-unsubscribe-url-stops-before-trailing-prose-test
  (is (match? {:url "https://example.com/u" :source :body}
              (subscription/from-message
               locales
               {:body "Unsubscribe: https://example.com/u Thank you for reading."}))))

(deftest commas-inside-a-direct-unsubscribe-url-are-preserved-test
  (is (match? {:url "https://example.com/u?t=a,b" :source :body}
              (subscription/from-message
               locales
               {:body "Unsubscribe: https://example.com/u?t=a,b"}))))

(deftest removed-anchor-text-cannot-label-an-unrelated-url-test
  (is (nil? (subscription/from-message
             locales
             {:body (str "Unsubscribe <a href=\"https://example.com/account\">Account details:</a> "
                         "https://example.com/shop")}))))

(deftest comma-cannot-discard-an-anchor-boundary-test
  (is (nil? (subscription/from-message
             locales
             {:body (str "Unsubscribe <a href=\"https://example.com/account\">Account details:</a>, "
                         "https://example.com/shop")}))))

(deftest a-link-that-hides-its-host-behind-credentials-is-refused-test
  (is (nil? (subscription/from-message
             locales {:headers {"list-unsubscribe" "<https://example.com@leave.example.net/u>"} :body "News updates"})))
  (is (nil? (subscription/from-message
             locales {:body "<a href=\"https://user:secret@example.net/u\">Unsubscribe</a>"}))))

(deftest an-overlong-link-is-refused-and-the-next-one-is-used-test
  (let [start "https://example.com/u?t="
        link (fn [length] (str start (apply str (repeat (- length (count start)) "a"))))
        longest (link 8192)
        overlong (link 8193)
        header (fn [& links] {:headers {"list-unsubscribe" (apply str (map #(str "<" % ">") links))}})
        anchor (fn [url] (str "<a href=\"" url "\">Unsubscribe</a>"))]
    (is (= {:url longest :source :list-unsubscribe} (subscription/from-message locales (header longest))))
    (is (= {:url "https://example.com/u" :source :list-unsubscribe}
           (subscription/from-message locales (header overlong "https://example.com/u"))))
    (is (= {:url "https://example.com/u" :source :body}
           (subscription/from-message locales (assoc (header overlong) :body (anchor "https://example.com/u")))))
    (is (= {:url "https://example.com/u" :source :body}
           (subscription/from-message
            locales {:body (str "<p>" (anchor overlong) "</p><p>Unsubscribe: https://example.com/u</p>")}))
        "an overlong anchor does not hide a usable text link")
    (doseq [body [(anchor overlong) (str "Unsubscribe: " overlong)
                  (str (anchor (str "http" (subs (link 8194) 5))) " Unsubscribe: https://example.com/u")
                  (str (anchor (str "https://user:secret@" (subs (link 8180) 8)))
                       " Unsubscribe: https://example.com/u")]]
      (is (nil? (subscription/from-message locales {:body body}))))))
