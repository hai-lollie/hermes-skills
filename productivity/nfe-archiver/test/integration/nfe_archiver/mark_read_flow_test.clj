(ns nfe-archiver.mark-read-flow-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [are deftest is testing]]
            [nfe-archiver.logic.bill :as bill]
            [nfe-archiver.plugin.cli :as cli]
            [nfe-archiver.plugin.state-store :as store]
            [nfe-archiver.scripted-mail :as scripted-mail]
            [nfe-archiver.workspace :as workspace])
  (:import [org.apache.pdfbox.pdmodel PDDocument PDPage PDPageContentStream]
           [org.apache.pdfbox.pdmodel.encryption AccessPermission StandardProtectionPolicy]
           [org.apache.pdfbox.pdmodel.font PDType1Font Standard14Fonts$FontName]))

(defn- pdf-bytes
  "A synthetic one-page PDF, locked with `password` when one is given."
  ([lines] (pdf-bytes lines nil))
  ([lines password]
   (let [output (java.io.ByteArrayOutputStream.)]
     (with-open [document (PDDocument.)]
       (.addPage document (PDPage.))
       (with-open [content (PDPageContentStream. document (.getPage document 0))]
         (.beginText content)
         (.setFont content (PDType1Font. Standard14Fonts$FontName/HELVETICA) 10)
         (.setLeading content 14)
         (.newLineAtOffset content 40 760)
         (doseq [line lines]
           (.showText content line)
           (.newLine content))
         (.endText content))
       (when password
         (.protect document (StandardProtectionPolicy. "owner-secret" password (AccessPermission.))))
       (.save document output))
     (.toByteArray output))))

(def ^:private invoice
  (delay (pdf-bytes ["DANFE" "Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000"
                     "CPF 000.000.000-00" "Data de emissão 03/03/2026"])))

(defn- gas-bill [& extra]
  (pdf-bytes (into ["Conta de gás" "Vencimento 01/01/2000" "Total a pagar 1,23" "CPF 000.000.000-00"] extra)))

(defn- mailbox
  "A workspace, settings and scripted mail holding `messages`: id -> {:pdfs [...] :subject s}."
  [messages]
  (let [directory (workspace/workspace! "nfe-mark")
        marks (atom [])
        refuse (atom false)
        mail (scripted-mail/mail-provider
              {:envelopes (mapv (fn [id] {:id id}) (sort (keys messages)))
               :read (fn [{:keys [id]}]
                       (let [{:keys [pdfs subject text anonymous?]} (messages id)]
                         (cond-> {:date "2026-03-10T12:00:00Z"
                                  :from [{:email "billing@gas.example"}]
                                  :subject (or subject "Synthetic")
                                  :text text
                                  :parts (mapv (fn [index] {:id (str index) :role "attachment" :mime "application/pdf"})
                                               (range (count pdfs)))}
                           (not anonymous?) (assoc :messageId (str "rfc-" id)))))
               :attachment (fn [{:keys [id]} {part :id}]
                             (nth (:pdfs (messages id)) (parse-long part)))
               :mark (fn [envelope]
                       (when @refuse
                         (throw (ex-info "synthetic refusal" {})))
                       (swap! marks conj envelope))})]
    {:mail mail
     :marks marks
     :refuse refuse
     :settings {:mail {:queries ["subject:conta"] :mark-read? true}
                :bills {"gas.example" {:company "gas-exemplo" :category "utility-bills"}}
                :destination {:type :proton-drive}
                :runtime-dir directory
                :state-file (str directory "/archive.edn")
                :tempfile (str directory "/archive.edn.tmp")
                :plan-file (str directory "/pending.edn")}}))

(defn- run!!
  "Run one command, answering its summary and what it printed."
  [{:keys [mail settings]} options]
  (let [output (java.io.StringWriter.)
        summary (binding [*out* output]
                  (cli/main! (merge {:settings settings :mail-providers [mail]} options)))]
    (assoc summary :output (str output))))

(defn- state [{:keys [settings]}]
  (store/read-state! (:state-file settings)))

(defn- ack!
  "Acknowledge every pending upload, as an operator who checked the remote copy."
  [box]
  (vec (for [[fiscal-id {:keys [sha256 remote-path]}] (:pending (state box))]
         (run!! box {:command :ack :fiscal-id fiscal-id :sha256 sha256 :remote-path remote-path
                     :destination-confirmed true :verified-at "2026-03-11T10:00:00-03:00"}))))

(defn- marked [{:keys [marks]}]
  (mapv (juxt :id :message-id) @marks))

(deftest mail-is-left-alone-unless-the-owner-opts-in
  (let [box (assoc-in (mailbox {"1" {:pdfs [(gas-bill)]}}) [:settings :mail :mark-read?] false)]
    (run!! box {:command :archive})
    (ack! box)
    (let [again (run!! box {:command :archive})]
      (is (= [] (marked box)))
      (is (not-any? #(contains? again %) [:marked-read :to-remind]))
      (is (not-any? :remind? (vals (:archived (state box))))))))

(deftest a-message-is-marked-read-once-after-its-document-is-archived
  (let [box (mailbox {"1" {:pdfs [@invoice]}})]
    (is (nil? (:marked-read (run!! box {:command :archive}))))
    (is (= [] (marked box)) "a pending upload is not saved yet")
    (let [[acknowledged] (ack! box)]
      (is (= 1 (:marked-read acknowledged)))
      (is (re-find #":marked-read 1" (:output acknowledged))))
    (run!! box {:command :archive})
    (is (= [["1" "rfc-1"]] (marked box)) "never twice, so it can be set unread again")))

(deftest mail-archived-before-the-option-is-marked-by-the-next-sweep
  (let [box (mailbox {"1" {:pdfs [@invoice]}})]
    (run!! (assoc-in box [:settings :mail :mark-read?] false) {:command :archive})
    (ack! (assoc-in box [:settings :mail :mark-read?] false))
    (is (= 1 (:marked-read (run!! box {:command :archive}))))
    (is (= [["1" "rfc-1"]] (marked box)))))

(deftest a-message-waits-for-all-of-its-documents
  (let [box (mailbox {"1" {:pdfs [@invoice (gas-bill "Conta em débito automático")]}})]
    (run!! box {:command :archive})
    (let [[first-ack second-ack] (ack! box)]
      (is (nil? (:marked-read first-ack)))
      (is (= 1 (:marked-read second-ack))))))

(deftest a-bill-without-automatic-debit-stays-unread-until-its-reminder-exists
  (let [box (mailbox {"1" {:pdfs [(gas-bill)]}})]
    (run!! box {:command :archive})
    (let [[acknowledged] (ack! box)
          [reminder] (:reminders (edn/read-string (slurp (get-in box [:settings :plan-file]))))]
      (is (= 1 (:to-remind acknowledged)))
      (is (= [] (marked box)))
      (is (= {:friendly-name "gas-exemplo" :category :utility-bills :issued-on "2026-03-10"
              :mail {:provider :scripted :envelope-id "1" :message-id "rfc-1"}}
             (select-keys reminder [:friendly-name :category :issued-on :mail])))
      (is (not (re-find #"gas-exemplo" (:output acknowledged))) "reports carry counts, not who bills you")
      (let [done (run!! box {:command :reminded :fiscal-id (:fiscal-id reminder)})]
        (is (= 1 (:marked-read done)))
        (is (nil? (:to-remind done)))
        (is (= [["1" "rfc-1"]] (marked box)))
        (is (nil? (:reminders (edn/read-string (slurp (get-in box [:settings :plan-file]))))))))))

(deftest a-reminder-that-is-not-owed-is-refused
  (let [box (mailbox {"1" {:pdfs [@invoice]}})]
    (run!! box {:command :archive})
    (ack! box)
    (is (= :no-reminder (try (run!! box {:command :reminded :fiscal-id "unknown"})
                             (catch clojure.lang.ExceptionInfo failure (:reason (ex-data failure))))))))

(deftest a-bill-on-automatic-debit-needs-no-reminder
  (doseq [message [{:pdfs [(gas-bill "CONTA EM DÉBITO AUTOMÁTICO")]}
                   {:pdfs [(gas-bill)] :subject "Fatura fechou e o débito automático está ativado"}
                   {:pdfs [(gas-bill)] :text "Seu débito automático está programado."}]]
    (testing (dissoc message :pdfs)
      (let [box (mailbox {"1" message})]
        (run!! box {:command :archive})
        (let [[acknowledged] (ack! box)]
          (is (= 1 (:marked-read acknowledged)))
          (is (nil? (:to-remind acknowledged))))))))

(deftest only-a-statement-of-automatic-debit-counts
  (are [text expected] (= expected (bill/automatic-debit? text))
    "o débito automático está ativado" true
    "Débito Automático\nprogramado" true
    "CONTA EM DÉBITO AUTOMÁTICO Banco 000" true
    "Sua fatura será debitada em débito automático." true
    "Será pago por débito automático" true
    "O débito automático está ativado. A fatura anterior foi paga." true
    "Cadastre o pagamento da fatura em débito automático." false
    "Cadastre sua conta em débito automático" false
    "Caso sua fatura esteja em débito automático, desconsidere" false
    "Se o débito automático está ativado, ignore" false
    "A fatura anterior tinha débito automático programado." false
    "Débito automático programado na fatura passada" false
    "Na última conta em débito automático" false
    "Débito automático conta de gás 01/2000 liquidada" false
    "Para cadastramento em Débito Automático: Banco 000" false
    "Deixe sua conta em débito automático" false
    "Quer sua conta em débito automático?" false
    "Coloque sua conta em débito automático" false
    "Inclua sua conta em débito automático" false
    "Ative: débito automático programado" false
    "Não perca tempo. Sua conta em débito automático" true
    nil false))

(deftest a-message-with-something-left-to-handle-is-never-marked
  (doseq [[label extra] {"a locked file" (pdf-bytes ["Vencimento 01/01/2000"] "123")
                         "an unreadable file" (.getBytes "not a pdf")}]
    (testing label
      (let [box (mailbox {"1" {:pdfs [@invoice extra]}})]
        (run!! box {:command :archive})
        (ack! box)
        (run!! box {:command :archive})
        (is (= [] (marked box)))))))

(deftest a-failed-mark-is-counted-and-tried-again
  (let [box (mailbox {"1" {:pdfs [@invoice]}})]
    (run!! box {:command :archive})
    (reset! (:refuse box) true)
    (let [[acknowledged] (ack! box)]
      (is (= 1 (:mark-read-failed acknowledged)))
      (is (nil? (:marked-read acknowledged))))
    (reset! (:refuse box) false)
    (is (= 1 (:marked-read (run!! box {:command :archive}))))
    (is (= [["1" "rfc-1"]] (marked box)))))

(deftest a-bill-archived-before-the-option-stays-unread
  (let [box (mailbox {"1" {:pdfs [(gas-bill)]}})
        off (assoc-in box [:settings :mail :mark-read?] false)]
    (run!! off {:command :archive})
    (ack! off)
    (run!! box {:command :archive})
    (is (= [] (marked box)) "nobody checked whether it needs a reminder")))

(deftest a-revised-document-holds-every-mail-that-carries-it
  (let [revised (pdf-bytes ["DANFE" "Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000"
                            "CPF 000.000.000-00" "Data de emissão 03/03/2026" "Item corrigido"])
        box (mailbox {"1" {:pdfs [@invoice]}})
        both (assoc box :mail (:mail (mailbox {"1" {:pdfs [@invoice]} "2" {:pdfs [revised]}})))]
    (run!! box {:command :archive})
    (is (= 1 (:revised (run!! both {:command :archive}))))
    (ack! box)
    (is (= [] (marked box)))
    (is (empty? (:mail-to-mark (state box))))))

(deftest a-different-copy-of-an-archived-document-stays-unread
  (let [box (mailbox {"1" {:pdfs [@invoice]}})
        corrected (mailbox {"2" {:pdfs [(pdf-bytes ["DANFE" "Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000"
                                                    "CPF 000.000.000-00" "Data de emissão 03/03/2026" "Carta de correção"])]}})
        later (assoc box :mail (:mail corrected))]
    (run!! box {:command :archive})
    (ack! box)
    (run!! later {:command :archive})
    (is (= [] (marked corrected)) "its content was not stored")))

(deftest mail-without-its-own-message-id-is-never-queued
  (let [box (mailbox {"1" {:pdfs [@invoice] :anonymous? true}})]
    (run!! box {:command :archive})
    (is (nil? (:mark-read-failed (first (ack! box)))))
    (is (= [] (marked box)))))
