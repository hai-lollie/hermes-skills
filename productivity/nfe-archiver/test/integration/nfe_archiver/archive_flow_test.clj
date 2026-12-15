(ns nfe-archiver.archive-flow-test
  (:require [clojure.java.io :as io]
            [matcher-combinators.matchers :as matchers]
            [nfe-archiver.plugin.cli :as cli]
            [nfe-archiver.plugin.state-store :as store]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [org.apache.pdfbox.pdmodel PDDocument PDPage PDPageContentStream]
           [org.apache.pdfbox.pdmodel.font PDType1Font Standard14Fonts$FontName]))

(defn- write-shopping-pdf!
  "Write a synthetic DANFE PDF for the complete archive flow."
  ([pdf-path] (write-shopping-pdf! pdf-path "0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000"))
  ([pdf-path access-key]
   (let [lines ["RECEBEMOS DE LOJA EXEMPLO LTDA OS PRODUTOS"
                "DANFE Documento Auxiliar da Nota Fiscal Eletrônica"
                (str "Chave de acesso " access-key)
                "Destinatário/Remetente"
                "Nome / Razão Social CNPJ / CPF Data de emissão"
                "Cliente Exemplo 000.000.000-00 07/12/2026"
                "Itens da nota fiscal"
                "Código Descrição do produto/serviço"
                "PROD1 Produto Exemplo"]
         document (PDDocument.)]
     (try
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
       (.save document (io/file pdf-path))
       (finally (.close document)))
     pdf-path)))

(defflow attachment-to-pending-upload-and-verified-archive-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-archive" (make-array FileAttribute 0)))
                 source-pdf (write-shopping-pdf! (str workspace "/source.pdf"))
                 envelope {:id "1"}
                 message {:messageId "rfc-1"
                          :subject "Seu pedido de Mop Shark Steam Vapor foi faturado"
                          :parts [{:id "5" :role "attachment" :mime "application/pdf" :filename "invoice.pdf"}]}
                 provider {:search! (fn [_query _page-token] {:envelopes [envelope] :nextPage nil})
                           :read! (fn [_envelope] message)
                           :attachment-bytes! (fn [_message _attachment]
                                                (Files/readAllBytes (.toPath (io/file source-pdf))))}
                 settings {:mail {:queries ["nfe"]}
                           :destination {:type :proton-drive :root "77_NFe"}
                           :runtime-dir workspace
                           :state-file (str workspace "/archive.edn")
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file (str workspace "/pending.edn")
                           :naming {:subject-names [{:pattern "Mop Shark" :name "MopShark"}]}}]
             {:workspace workspace :provider provider :settings settings}))}
  (flow/flow "an attached DANFE becomes one durable pending upload"
             [provider (flow/get-state :provider)
              settings (flow/get-state :settings)
              state-file (flow/return (:state-file settings))
              first-run (flow/invoke #(cli/main! {:command :archive :provider provider :settings settings}))
              second-run (flow/invoke #(cli/main! {:command :archive :provider provider :settings settings}))
              state (flow/invoke #(store/read-state! state-file))]
             (match? {:pending 1 :challenges 0 :errors []} first-run)
             (match? {:pending 1 :challenges 0 :errors []} second-run)
             (match? {:pending {"00000000000000000000000000000000000000000000"
                                {:remote-path "77_NFe/2026/shopping/00000000000-MopShark-nfe.pdf"
                                 :override false :sha256 string?}}
                      :archived {}}
                     state)
             (match? #{"OWNER_READ" "OWNER_WRITE"}
                     (set (map str (Files/getPosixFilePermissions
                                    (.toPath (io/file (:plan-file settings)))
                                    (make-array java.nio.file.LinkOption 0))))))
  (flow/flow "only verified acknowledgement archives and removes the local PDF"
             [provider (flow/get-state :provider)
              settings (flow/get-state :settings)
              state-file (flow/return (:state-file settings))
              local-path (flow/invoke #(-> (store/read-state! state-file)
                                           (get-in [:pending "00000000000000000000000000000000000000000000" :local-path])))
              fingerprint (flow/invoke #(get-in (store/read-state! state-file)
                                                [:pending "00000000000000000000000000000000000000000000" :sha256]))
              remote-path (flow/invoke #(get-in (store/read-state! state-file)
                                                [:pending "00000000000000000000000000000000000000000000" :remote-path]))
              truthy-ack (flow/invoke #(try
                                         (cli/main! {:command :ack
                                                     :provider provider
                                                     :settings settings
                                                     :fiscal-id "00000000000000000000000000000000000000000000"
                                                     :destination-confirmed true
                                                     :sha256 fingerprint
                                                     :remote-path remote-path
                                                     :verified-at "2026-12-14T17:58:00-03:00"
                                                     :verify! (fn [_evidence] {:verified :unknown})})
                                         (catch clojure.lang.ExceptionInfo exception
                                           (ex-data exception))))
              preserved-after-truthy (flow/invoke
                                      #(let [state (store/read-state! state-file)
                                             plan (store/read-state! (:plan-file settings))]
                                         {:pending (count (:pending state))
                                          :plan-pending (count (:pending plan))
                                          :local-exists (.exists (io/file local-path))}))
              missing-time (flow/invoke #(try
                                           (cli/main! {:command :ack
                                                       :provider provider
                                                       :settings settings
                                                       :fiscal-id "00000000000000000000000000000000000000000000"
                                                       :destination-confirmed true
                                                       :size 1234})
                                           (catch clojure.lang.ExceptionInfo exception
                                             (ex-data exception))))
              rejected (flow/invoke #(try
                                       (cli/main! {:command :ack
                                                   :provider provider
                                                   :settings settings
                                                   :fiscal-id "00000000000000000000000000000000000000000000"
                                                   :sha256 fingerprint
                                                   :remote-path remote-path
                                                   :verified-at "2026-12-14T17:59:00-03:00"
                                                   :size 1234})
                                       (catch clojure.lang.ExceptionInfo exception
                                         (ex-data exception))))
              acknowledged (flow/invoke #(cli/main! {:command :ack
                                                     :provider provider
                                                     :settings settings
                                                     :fiscal-id "00000000000000000000000000000000000000000000"
                                                     :sha256 fingerprint
                                                     :remote-path remote-path
                                                     :destination-confirmed true
                                                     :verified-at "2026-12-14T18:00:00-03:00"
                                                     :size 1234}))
              state (flow/invoke #(store/read-state! state-file))]
             (match? {:reason :unverified-destination} truthy-ack)
             (match? {:pending 1 :plan-pending 1 :local-exists true} preserved-after-truthy)
             (match? {:reason :invalid-verification} missing-time)
             (match? {:reason :unverified-destination} rejected)
             (match? {:pending 0 :archived 1} acknowledged)
             (match? {:pending {}
                      :archived {"00000000000000000000000000000000000000000000"
                                 {:verified-at "2026-12-14T18:00:00-03:00" :size 1234}}}
                     state)
             (match? {:pending []} (store/read-state! (:plan-file settings)))
             (match? false (.exists (io/file local-path)))))

(defflow two-messages-keep-their-own-friendly-names-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-multi-archive" (make-array FileAttribute 0)))
                 first-pdf (write-shopping-pdf! (str workspace "/first.pdf"))
                 second-pdf (write-shopping-pdf! (str workspace "/second.pdf")
                                                 "0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0001")
                 envelopes [{:id "1"} {:id "2"}]
                 messages {"1" {:messageId "rfc-1"
                                :subject "Mop Shark foi faturado"
                                :parts [{:id "5" :role "attachment" :mime "application/pdf"}]}
                           "2" {:messageId "rfc-2"
                                :subject "Other Shop foi faturado"
                                :parts [{:id "6" :role "attachment" :mime "application/pdf"}]}}
                 provider {:search! (fn [_query _page-token] {:envelopes envelopes :nextPage nil})
                           :read! (fn [envelope] (get messages (:id envelope)))
                           :attachment-bytes! (fn [message _attachment]
                                                (Files/readAllBytes
                                                 (.toPath (io/file (if (= "1" (:id message)) first-pdf second-pdf)))))}
                 settings {:mail {:queries ["nfe"]}
                           :destination {:type :proton-drive :root "77_NFe"}
                           :runtime-dir workspace
                           :state-file (str workspace "/archive.edn")
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file (str workspace "/pending.edn")
                           :naming {:subject-names [{:pattern "Mop Shark" :name "MopShark"}
                                                    {:pattern "Other Shop" :name "OtherShop"}]}}]
             {:provider provider :settings settings}))}
  (flow/flow "each attachment inherits only its own message's naming evidence"
             [provider (flow/get-state :provider)
              settings (flow/get-state :settings)
              state-file (flow/return (:state-file settings))
              _ (flow/invoke #(cli/main! {:command :archive :provider provider :settings settings}))
              state (flow/invoke #(store/read-state! state-file))]
             (match? {:pending {"00000000000000000000000000000000000000000000" {:friendly-name "MopShark"}
                                "00000000000000000000000000000000000000000001" {:friendly-name "OtherShop"}}}
                     state)))

(defflow local-config-preserves-nested-public-settings-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-config-merge" (make-array FileAttribute 0)))
                 source-pdf (write-shopping-pdf! (str workspace "/source.pdf"))
                 config-path (str workspace "/config.edn")
                 public-config {:mail {:queries ["nfe"]}
                                :destination {:type :proton-drive :root "CustomRoot" :override false}
                                :runtime-dir workspace
                                :state-file (str workspace "/archive.edn")
                                :tempfile (str workspace "/archive.edn.tmp")
                                :plan-file (str workspace "/pending.edn")
                                :naming {:subject-names [{:pattern "Mop Shark" :name "MopShark"}]}}
                 envelope {:id "1"}
                 message {:messageId "rfc-config"
                          :subject "Mop Shark foi faturado"
                          :parts [{:id "5" :role "attachment" :mime "application/pdf"}]}
                 provider {:search! (fn [_query _page-token] {:envelopes [envelope] :nextPage nil})
                           :read! (fn [_envelope] message)
                           :attachment-bytes! (fn [_message _attachment]
                                                (Files/readAllBytes (.toPath (io/file source-pdf))))}]
             (spit config-path (pr-str public-config))
             (spit (str workspace "/config.local.edn")
                   (pr-str {:destination {:override true}
                            :naming {:issuer-names [{:pattern "Other Issuer" :name "OtherIssuer"}]}}))
             {:workspace workspace :config-path config-path :provider provider}))}
  (flow/flow "a local override preserves destination type, root and naming rules"
             [workspace (flow/get-state :workspace)
              config-path (flow/get-state :config-path)
              provider (flow/get-state :provider)
              _ (flow/invoke #(cli/main! {:command :archive :provider provider :config config-path}))
              state (flow/invoke #(store/read-state! (str workspace "/archive.edn")))]
             (match? {:pending {"00000000000000000000000000000000000000000000"
                                {:friendly-name "MopShark"
                                 :override true
                                 :remote-path "CustomRoot/2026/shopping/00000000000-MopShark-nfe.pdf"}}}
                     state)))

(defflow revised-attachment-never-overwrites-a-pending-download-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-versioned" (make-array FileAttribute 0)))
                 source-pdf (write-shopping-pdf! (str workspace "/source.pdf"))
                 first-bytes (Files/readAllBytes (.toPath (io/file source-pdf)))
                 second-bytes (byte-array (concat (seq first-bytes) [10]))
                 attachment-bytes (atom first-bytes)
                 envelope {:id "1"}
                 message {:messageId "rfc-versioned"
                          :subject "Mop Shark foi faturado"
                          :parts [{:id "5" :role "attachment" :mime "application/pdf"}]}
                 provider {:search! (fn [_query _page-token] {:envelopes [envelope] :nextPage nil})
                           :read! (fn [_envelope] message)
                           :attachment-bytes! (fn [_message _attachment] @attachment-bytes)}
                 settings {:mail {:queries ["nfe"]}
                           :destination {:type :proton-drive :root "77_NFe"}
                           :runtime-dir workspace
                           :state-file (str workspace "/archive.edn")
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file (str workspace "/pending.edn")
                           :naming {:subject-names [{:pattern "Mop Shark" :name "MopShark"}]}}]
             {:first-bytes first-bytes :second-bytes second-bytes
              :attachment-bytes attachment-bytes :provider provider :settings settings}))}
  (flow/flow "the second download version receives a distinct immutable path"
             [first-bytes (flow/get-state :first-bytes)
              second-bytes (flow/get-state :second-bytes)
              attachment-bytes (flow/get-state :attachment-bytes)
              provider (flow/get-state :provider)
              settings (flow/get-state :settings)
              state-file (flow/return (:state-file settings))
              _ (flow/invoke #(cli/main! {:command :archive :provider provider :settings settings}))
              first-path (flow/invoke #(get-in (store/read-state! state-file)
                                               [:pending "00000000000000000000000000000000000000000000" :local-path]))
              _ (flow/invoke #(reset! attachment-bytes second-bytes))
              _ (flow/invoke #(cli/main! {:command :archive :provider provider :settings settings}))
              second-path (flow/invoke #(get-in (store/read-state! state-file)
                                                [:pending "00000000000000000000000000000000000000000000" :local-path]))]
             (match? {:distinct-paths true
                      :first-version (vec first-bytes)
                      :second-version (vec second-bytes)}
                     {:distinct-paths (not= first-path second-path)
                      :first-version (vec (Files/readAllBytes (.toPath (io/file first-path))))
                      :second-version (vec (Files/readAllBytes (.toPath (io/file second-path))))})))

(defflow injected-destination-delivers-and-verifies-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-injected" (make-array FileAttribute 0)))
                 source-pdf (write-shopping-pdf! (str workspace "/source.pdf"))
                 envelope {:id "1"}
                 message {:messageId "rfc-1"
                          :subject "Mop Shark foi faturado"
                          :parts [{:id "5" :role "attachment" :mime "application/pdf"}]}
                 provider {:search! (fn [_query _page-token] {:envelopes [envelope] :nextPage nil})
                           :read! (fn [_envelope] message)
                           :attachment-bytes! (fn [_message _attachment]
                                                (Files/readAllBytes (.toPath (io/file source-pdf))))}
                 settings {:mail {:queries ["nfe"]}
                           :destination {:type :injected :root "InjectedRoot"}
                           :runtime-dir workspace
                           :state-file (str workspace "/archive.edn")
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file (str workspace "/pending.edn")
                           :naming {:subject-names [{:pattern "Mop Shark" :name "MopShark"}]}}]
             {:workspace workspace :provider provider :settings settings}))}
  (flow/flow "injected effects deliver and verify the pending invoice"
             [provider (flow/get-state :provider)
              settings (flow/get-state :settings)
              state-file (flow/return (:state-file settings))
              _ (flow/invoke #(cli/main! {:command :archive :provider provider :settings settings}))
              upload-calls (flow/invoke #(atom 0))
              verify-calls (flow/invoke #(atom 0))
              verification-clock (flow/invoke #(atom 0))
              local-path (flow/invoke #(get-in (store/read-state! state-file)
                                               [:pending "00000000000000000000000000000000000000000000" :local-path]))
              invalid-time-delivery (flow/invoke
                                     #(try
                                        (cli/main! {:command :deliver
                                                    :provider provider
                                                    :settings settings
                                                    :verified-at "not-a-time"
                                                    :upload! (fn [_document]
                                                               (swap! upload-calls inc)
                                                               {:action :store})
                                                    :verify! (fn [_evidence] {:verified true})})
                                        (catch clojure.lang.ExceptionInfo exception
                                          (ex-data exception))))
              rejected-delivery (flow/invoke
                                 #(try
                                    (cli/main! {:command :deliver
                                                :provider provider
                                                :settings settings
                                                :verified-at "2026-12-14T17:58:00-03:00"
                                                :verification-time! (fn []
                                                                      (swap! verification-clock inc)
                                                                      "2026-12-14T18:01:00-03:00")
                                                :size 1234
                                                :upload! (fn [_document]
                                                           (swap! upload-calls inc)
                                                           {:action :store :stored {:exists? true :size 1234}})
                                                :verify! (fn [_evidence]
                                                           (swap! verify-calls inc)
                                                           {:verified "false"})})
                                    (catch clojure.lang.ExceptionInfo exception
                                      (ex-data exception))))
              preserved-delivery (flow/invoke
                                  #(let [state (store/read-state! state-file)
                                         plan (store/read-state! (:plan-file settings))]
                                     {:pending (count (:pending state))
                                      :plan-pending (count (:pending plan))
                                      :local-exists (.exists (io/file local-path))}))
              delivered (flow/invoke #(cli/main!
                                       {:command :deliver
                                        :provider provider
                                        :settings settings
                                        :verified-at "2026-12-14T18:00:00-03:00"
                                        :verification-time! (fn [] "2026-12-14T18:01:00-03:00")
                                        :size 1234
                                        :upload! (fn [_document]
                                                   (swap! upload-calls inc)
                                                   {:action :store :stored {:exists? true :size 1234}})
                                        :verify! (fn [_evidence]
                                                   (swap! verify-calls inc)
                                                   {:verified true})}))
              state (flow/invoke #(store/read-state! state-file))]
             (match? {:reason :invalid-verification} invalid-time-delivery)
             (match? {:delivered 0 :browser-required 0 :pending 1 :archived 0 :needs-review 1}
                     rejected-delivery)
             (match? {:pending 1 :plan-pending 1 :local-exists true} preserved-delivery)
             (match? {:delivered 1 :browser-required 0 :pending 0 :archived 1} delivered)
             (match? 2 @upload-calls)
             (match? 2 @verify-calls)
             (match? 0 @verification-clock)
             (match? {:pending {}
                      :archived {"00000000000000000000000000000000000000000000"
                                 {:remote-path "InjectedRoot/2026/shopping/00000000000-MopShark-nfe.pdf"
                                  :verified-at "2026-12-14T18:01:00-03:00"}}}
                     state)))

(defflow malformed-pdf-does-not-poison-a-valid-sibling-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-poison" (make-array FileAttribute 0)))
                 source-pdf (write-shopping-pdf! (str workspace "/source.pdf"))
                 envelope {:id "1"}
                 message {:messageId "rfc-1"
                          :subject "Mop Shark foi faturado"
                          :parts [{:id "good" :role "attachment" :mime "application/pdf"}
                                  {:id "bad" :role "attachment" :mime "application/pdf"}
                                  {:id "failed" :role "attachment" :mime "application/pdf"}]}
                 provider {:search! (fn [_query _page-token] {:envelopes [envelope] :nextPage nil})
                           :read! (fn [_envelope] message)
                           :attachment-bytes! (fn [_message attachment]
                                                (case (:id attachment)
                                                  "bad" (.getBytes "not a pdf" java.nio.charset.StandardCharsets/UTF_8)
                                                  "failed" (throw (ex-info "provider unavailable" {:provider :test}))
                                                  (Files/readAllBytes (.toPath (io/file source-pdf)))))}
                 settings {:mail {:queries ["nfe"]}
                           :destination {:type :proton-drive :root "77_NFe"}
                           :runtime-dir workspace
                           :state-file (str workspace "/archive.edn")
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file (str workspace "/pending.edn")
                           :naming {:subject-names [{:pattern "Mop Shark" :name "MopShark"}]}}]
             {:provider provider :settings settings}))}
  (flow/flow "one malformed attachment is isolated from the valid invoice"
             [provider (flow/get-state :provider)
              settings (flow/get-state :settings)
              state-file (flow/return (:state-file settings))
              summary (flow/invoke #(cli/main! {:command :archive :provider provider :settings settings}))
              state (flow/invoke #(store/read-state! state-file))]
             (match? {:pending 1 :challenges 0
                      :errors (matchers/in-any-order
                               [{:message-id "rfc-1" :reason :invalid-pdf}
                                {:message-id "rfc-1" :reason :attachment-failed}])}
                     summary)
             (match? {:pending {"00000000000000000000000000000000000000000000"
                                {:remote-path "77_NFe/2026/shopping/00000000000-MopShark-nfe.pdf"}}}
                     state)))

(defflow acknowledgement-rejects-a-different-pending-fingerprint-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-ack-version" (make-array FileAttribute 0)))
                 old-path (str workspace "/old.pdf")
                 new-path (str workspace "/new.pdf")
                 state-file (str workspace "/archive.edn")
                 settings {:destination {:type :proton-drive :root "77_NFe"}
                           :runtime-dir workspace
                           :state-file state-file
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file (str workspace "/pending.edn")}
                 state {:pending {"fiscal-id" {:fiscal-id "fiscal-id"
                                               :local-path new-path
                                               :sha256 "new-fingerprint"
                                               :remote-path "77_NFe/new.pdf"}}
                        :archived {}}]
             (spit old-path "old")
             (spit new-path "new")
             (store/save-state! state-file (:tempfile settings) state)
             {:settings settings :state-file state-file :new-path new-path}))}
  (flow/flow "old verification cannot acknowledge a replacement pending version"
             [settings (flow/get-state :settings)
              state-file (flow/get-state :state-file)
              new-path (flow/get-state :new-path)
              refusal (flow/invoke #(try
                                      (cli/main! {:command :ack :fiscal-id "fiscal-id"
                                                  :sha256 "old-fingerprint"
                                                  :remote-path "77_NFe/new.pdf"
                                                  :verified-at "2026-12-14T18:00:00-03:00"
                                                  :destination-confirmed true
                                                  :settings settings})
                                      (catch clojure.lang.ExceptionInfo exception
                                        (ex-data exception))))]
             (match? {:reason :changed-pending-document} refusal)
             (match? {:pending {"fiscal-id" {:sha256 "new-fingerprint"}} :archived {}}
                     (store/read-state! state-file))
             (match? true (.exists (io/file new-path)))))

(defflow acknowledgement-rejects-a-different-pending-destination-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-ack-destination" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")
                 state-file (str workspace "/archive.edn")
                 settings {:destination {:type :proton-drive :root "77_NFe"}
                           :runtime-dir workspace
                           :state-file state-file
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file (str workspace "/pending.edn")}]
             (spit local-path "same content")
             (let [fingerprint (store/file-sha256! local-path)
                   state {:pending {"fiscal-id" {:fiscal-id "fiscal-id"
                                                 :local-path local-path
                                                 :sha256 fingerprint
                                                 :remote-path "77_NFe/new.pdf"}}
                          :archived {}}]
               (store/save-state! state-file (:tempfile settings) state)
               {:settings settings :state-file state-file :local-path local-path
                :fingerprint fingerprint})))}
  (flow/flow "old destination confirmation cannot acknowledge a replacement path"
             [settings (flow/get-state :settings)
              state-file (flow/get-state :state-file)
              local-path (flow/get-state :local-path)
              fingerprint (flow/get-state :fingerprint)
              refusal (flow/invoke #(try
                                      (cli/main! {:command :ack :fiscal-id "fiscal-id"
                                                  :sha256 fingerprint
                                                  :remote-path "77_NFe/old.pdf"
                                                  :verified-at "2026-12-14T18:00:00-03:00"
                                                  :destination-confirmed true
                                                  :settings settings})
                                      (catch clojure.lang.ExceptionInfo exception
                                        (ex-data exception))))]
             (match? {:reason :changed-pending-document} refusal)
             (match? {:pending {"fiscal-id" {:remote-path "77_NFe/new.pdf"}} :archived {}}
                     (store/read-state! state-file))
             (match? true (.exists (io/file local-path)))))

(defflow delivery-continues-after-one-verification-failure-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-delivery-recovery" (make-array FileAttribute 0)))
                 io-path (str workspace "/io.pdf")
                 bad-path (str workspace "/bad.pdf")
                 good-path (str workspace "/good.pdf")
                 state-file (str workspace "/archive.edn")]
             (spit io-path "io")
             (spit bad-path "bad")
             (spit good-path "good")
             (let [state {:pending (array-map
                                    "io" {:fiscal-id "io" :local-path io-path
                                          :sha256 (store/file-sha256! io-path)
                                          :remote-path "77_NFe/io.pdf"}
                                    "bad" {:fiscal-id "bad" :local-path bad-path
                                           :sha256 (store/file-sha256! bad-path)
                                           :remote-path "77_NFe/bad.pdf"}
                                    "good" {:fiscal-id "good" :local-path good-path
                                            :sha256 (store/file-sha256! good-path)
                                            :remote-path "77_NFe/good.pdf"})
                          :archived {}}
                   settings {:destination {:type :injected :root "77_NFe"}
                             :runtime-dir workspace
                             :state-file state-file
                             :tempfile (str workspace "/archive.edn.tmp")
                             :plan-file (str workspace "/pending.edn")}]
               (store/save-state! state-file (:tempfile settings) state)
               {:settings settings :state-file state-file :io-path io-path
                :bad-path bad-path :good-path good-path})))}
  (flow/flow "ordinary and verification failures stay pending while the next document archives"
             [settings (flow/get-state :settings)
              state-file (flow/get-state :state-file)
              io-path (flow/get-state :io-path)
              bad-path (flow/get-state :bad-path)
              good-path (flow/get-state :good-path)
              summary (flow/invoke #(cli/main!
                                     {:command :deliver :settings settings
                                      :verified-at "2026-12-14T18:00:00-03:00"
                                      :upload! (fn [document]
                                                 (if (= "io" (:fiscal-id document))
                                                   (throw (java.io.IOException. "offline"))
                                                   {:status :uploaded}))
                                      :verify! (fn [evidence]
                                                 {:verified (= "good" (get-in evidence [:document :fiscal-id]))})}))]
             (match? {:delivered 1 :browser-required 0 :needs-review 2 :pending 2 :archived 1}
                     summary)
             (match? {:pending {"io" {:fiscal-id "io"} "bad" {:fiscal-id "bad"}}
                      :archived {"good" {:fiscal-id "good"}}}
                     (store/read-state! state-file))
             (match? true (.exists (io/file io-path)))
             (match? true (.exists (io/file bad-path)))
             (match? false (.exists (io/file good-path)))))

(defflow committed-acknowledgement-survives-plan-write-failure-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-plan-failure" (make-array FileAttribute 0)))
                 local-path (str workspace "/invoice.pdf")
                 state-file (str workspace "/archive.edn")
                 settings {:destination {:type :injected :root "77_NFe"}
                           :runtime-dir workspace
                           :state-file state-file
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file workspace}
                 state {:pending {"fiscal-id" {:fiscal-id "fiscal-id"
                                               :local-path local-path
                                               :sha256 nil
                                               :remote-path "77_NFe/invoice.pdf"}}
                        :archived {}}]
             (spit local-path "content")
             (let [state (assoc-in state [:pending "fiscal-id" :sha256]
                                   (store/file-sha256! local-path))]
               (store/save-state! state-file (:tempfile settings) state)
               {:settings settings :state-file state-file :local-path local-path})))}
  (flow/flow "a committed archive is reported delivered even if the plan cannot be rewritten"
             [settings (flow/get-state :settings)
              state-file (flow/get-state :state-file)
              local-path (flow/get-state :local-path)
              summary (flow/invoke #(cli/main!
                                     {:command :deliver :settings settings
                                      :verified-at "2026-12-14T18:00:00-03:00"
                                      :upload! (fn [_document] {:status :uploaded})
                                      :verify! (fn [_evidence] {:verified true})}))]
             (match? {:delivered 1 :browser-required 0 :pending 0 :archived 1} summary)
             (match? {:pending {} :archived {"fiscal-id" {:sha256 string?}}}
                     (store/read-state! state-file))
             (match? false (.exists (io/file local-path)))))

(defflow proton-actions-never-acknowledge-pending-outcomes-flow
  {:init (fn []
           (let [workspace (str (Files/createTempDirectory "nfe-proton-actions" (make-array FileAttribute 0)))
                 state-file (str workspace "/archive.edn")
                 documents (mapv (fn [fiscal-id]
                                   (let [local-path (str workspace "/" fiscal-id ".pdf")]
                                     (spit local-path fiscal-id)
                                     {:fiscal-id fiscal-id
                                      :local-path local-path
                                      :remote-path (str "77_NFe/2026/health/" fiscal-id ".pdf")}))
                                 ["browser" "ignore" "review" "unknown" "failed"])
                 settings {:destination {:type :injected :root "77_NFe" :override true}
                           :state-file state-file
                           :tempfile (str workspace "/archive.edn.tmp")
                           :plan-file (str workspace "/pending.edn")}
                 state {:pending (into {} (map (juxt :fiscal-id identity) documents))
                        :archived {}}]
             (store/save-state! state-file (:tempfile settings) state)
             (spit (:plan-file settings) (pr-str {:pending documents :challenges []}))
             {:settings settings :documents documents}))}
  (flow/flow "Proton action outcomes stay pending even with a true verifier"
             [settings (flow/get-state :settings)
              documents (flow/get-state :documents)
              outcome (flow/invoke
                       #(cli/main!
                         {:command :deliver
                          :settings settings
                          :verified-at "2026-12-14T18:00:00-03:00"
                          :upload! (fn [document]
                                     (case (:fiscal-id document)
                                       "browser" {:action :browser-required}
                                       "ignore" {:action :ignore}
                                       "review" {:action :needs-review}
                                       "unknown" {:status :unexpected}
                                       "failed" {:status :failed}))
                          :verify! (fn [_evidence] {:verified true})}))
              state (flow/invoke #(store/read-state! (:state-file settings)))
              plan (flow/invoke #(store/read-state! (:plan-file settings)))]
             (match? {:delivered 0 :browser-required 1 :ignored 1 :needs-review 3
                      :pending 5 :archived 0}
                     outcome)
             (match? 5 (count (:pending state)))
             (match? 5 (count (:pending plan)))
             (match? [true true true true true]
                     (mapv #(.exists (io/file (:local-path %))) documents))))
