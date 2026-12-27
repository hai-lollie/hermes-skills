;; Append the review-driven tests; structural edits follow with clojure-mcp.
(ns nfe-archiver.repeated-sweep-flow-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [nfe-archiver.plugin.cli :as cli]
            [nfe-archiver.plugin.pdf :as pdf]
            [nfe-archiver.plugin.state-store :as store]
            [nfe-archiver.scripted-mail :as scripted-mail]
            [nfe-archiver.workspace :as workspace])
  (:import [org.apache.pdfbox.pdmodel PDDocument PDPage PDPageContentStream]
           [org.apache.pdfbox.pdmodel.common PDRectangle]
           [org.apache.pdfbox.pdmodel.font PDType1Font Standard14Fonts$FontName]
           [org.apache.pdfbox.pdmodel.graphics.state RenderingMode]
           [org.apache.pdfbox.pdmodel.interactive.annotation PDAnnotationSquare]))

(defn- invoice-bytes
  "A synthetic DANFE with one product line and a printed regeneration stamp.
  `:bar` fills a rectangle that wide; `:note` pins a square annotation that wide.
  `:x` moves the text, `:gray` recolours it, `:mode` sets how it is painted and
  `:stroke` its outline's gray. `:under` draws a rectangle that wide beneath blank text."
  ([product stamp] (invoice-bytes product stamp {}))
  ([product stamp {:keys [bar note x gray mode stroke under]}]
   (let [output (java.io.ByteArrayOutputStream.)]
     (with-open [document (PDDocument.)]
       (let [page (PDPage.)
             font (PDType1Font. Standard14Fonts$FontName/HELVETICA)]
         (.addPage document page)
         (with-open [content (PDPageContentStream. document page)]
           (when under
             (.addRect content 45 302 under 5)
             (.fill content)
             (.beginText content)
             (.setFont content font 20)
             (.newLineAtOffset content 40 300)
             (.showText content "TOTAL                    ")
             (.endText content))
           (.beginText content)
           (.setFont content font 10)
           (.setLeading content 14)
           (when gray
             (.setNonStrokingColor content (float gray)))
           (when stroke
             (.setStrokingColor content (float stroke)))
           (when mode
             (.setRenderingMode content mode))
           (.newLineAtOffset content (or x 40) 760)
           (doseq [line ["DANFE Documento Auxiliar da Nota Fiscal Eletrônica"
                         "Chave de acesso 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000 0000"
                         "Destinatário/Remetente"
                         "Nome / Razão Social CNPJ / CPF Data de emissão"
                         "Cliente Exemplo 000.000.000-00 03/03/2026"
                         (str "PROD1 " product)
                         (str stamp "u00000000000100")]]
             (.showText content line)
             (.newLine content))
           (.endText content)
           (when bar
             (.addRect content 40 500 bar 10)
             (.fill content)))
         (when note
           (.setAnnotations page [(doto (PDAnnotationSquare.)
                                    (.setRectangle (PDRectangle. 40 400 note 10)))])))
       (.save document output))
     (.toByteArray output))))

(defn- mailbox-holding
  "A scripted mailbox whose single attachment is read from `attachment` on each sweep."
  [attachment]
  (scripted-mail/mail-provider
   {:envelopes [{:id "1"}]
    :read (fn [_envelope]
            {:messageId "rfc-1"
             :subject "Synthetic invoice"
             :parts [{:id "5" :role "attachment" :mime "application/pdf"}]})
    :attachment (fn [_message _attachment] @attachment)}))

(defn- sweep-settings []
  (let [directory (workspace/workspace! "nfe-review")]
    {:mail {:queries ["subject:nfe"]}
     :destination {:type :proton-drive}
     :runtime-dir directory
     :state-file (str directory "/archive.edn")
     :tempfile (str directory "/archive.edn.tmp")
     :plan-file (str directory "/pending.edn")}))

(defn- sweep! [mail settings]
  (let [output (java.io.StringWriter.)
        summary (binding [*out* output]
                  (cli/main! {:command :archive :mail-providers [mail] :settings settings}))]
    {:summary summary
     :output (str output)
     :pending (first (vals (:pending (store/read-state! (:state-file settings)))))}))

(defn- downloads [settings]
  (->> (file-seq (io/file (:runtime-dir settings) "downloads"))
       (filter #(.isFile ^java.io.File %))
       (map str)
       set))

(defn- resweep!
  "Sweep one attachment, then its replacement; both results and the settings."
  [original replacement]
  (let [settings (sweep-settings)
        attachment (atom original)
        mail (mailbox-holding attachment)
        first-run (sweep! mail settings)
        _ (reset! attachment replacement)]
    {:settings settings :mail mail :first-run first-run :again (sweep! mail settings)}))

(deftest a-new-regeneration-stamp-keeps-the-first-copy
  (let [{:keys [settings first-run again]}
        (resweep! (invoice-bytes "Original product" "20260101" {:bar 100})
                  (invoice-bytes "Original product" "20260202" {:bar 100}))]
    (is (= (:pending first-run) (:pending again)))
    (is (= #{(:local-path (:pending first-run))} (downloads settings)))
    (is (nil? (:revised (:summary again))))))

(deftest a-corrected-invoice-replaces-the-pending-copy-and-is-reported
  (let [settings (sweep-settings)
        attachment (atom (invoice-bytes "Original product" "20260101"))
        mail (mailbox-holding attachment)
        first-run (sweep! mail settings)
        _ (reset! attachment (invoice-bytes "Corrected product" "20260101"))
        again (sweep! mail settings)]
    (is (not= (:sha256 (:pending first-run)) (:sha256 (:pending again))))
    (is (= #{(:local-path (:pending again))} (downloads settings))
        "the superseded download is removed")
    (is (= 1 (:revised (:summary again))))))

(deftest a-correction-drawn-outside-the-text-is-reported
  (let [{:keys [settings first-run again]}
        (resweep! (invoice-bytes "Original product" "20260101" {:bar 100})
                  (invoice-bytes "Original product" "20260101" {:bar 200}))]
    (is (= 1 (:revised (:summary again))))
    (is (not= (:sha256 (:pending first-run)) (:sha256 (:pending again))))
    (is (= #{(:local-path (:pending again))} (downloads settings)))))

(deftest a-correction-that-moves-recolours-or-hides-text-is-reported
  (doseq [[original change] [[{} {:x 300}]
                             [{} {:gray 0.6}]
                             [{} {:mode RenderingMode/NEITHER}]
                             [{:mode RenderingMode/FILL_STROKE} {:mode RenderingMode/FILL_STROKE :stroke 0.6}]
                             [{:under 60} {:under 100}]]]
    (testing change
      (let [{:keys [again]} (resweep! (invoice-bytes "Original product" "20260101" original)
                                      (invoice-bytes "Original product" "20260101" change))]
        (is (= 1 (:revised (:summary again))))))))

(deftest text-used-as-a-clip-cannot-be-compared
  (let [path (str (workspace/workspace! "nfe-review") "/clip.pdf")]
    (io/copy (invoice-bytes "Original product" "20260101" {:mode RenderingMode/NEITHER_CLIP})
             (io/file path))
    (is (false? (pdf/same-drawing! path path)))))

(deftest a-very-long-pdf-is-not-drawn-for-comparison
  (let [path (str (workspace/workspace! "nfe-review") "/long.pdf")
        save-pages! (fn [pages]
                      (with-open [document (PDDocument.)]
                        (dotimes [_ pages]
                          (.addPage document (PDPage.)))
                        (.save document path)))]
    (save-pages! 50)
    (is (= 100 (count (pdf/drawing! path))) "each page is drawn twice")
    (save-pages! 51)
    (is (nil? (pdf/drawing! path)))))

(deftest an-annotated-pdf-is-a-revision-unless-its-bytes-are-unchanged
  (let [changed (invoice-bytes "Original product" "20260202" {:note 100})
        {:keys [settings mail again]}
        (resweep! (invoice-bytes "Original product" "20260101" {:note 100}) changed)
        unchanged (sweep! mail settings)]
    (is (= 1 (:revised (:summary again))))
    (is (nil? (:revised (:summary unchanged))))
    (is (= (:pending again) (:pending unchanged)))))

(deftest a-pdf-that-cannot-be-drawn-is-kept-as-a-revision
  (with-redefs [pdf/drawing! (fn [_path] (throw (java.io.IOException. "synthetic render failure")))]
    (let [{:keys [again]} (resweep! (invoice-bytes "Original product" "20260101")
                                    (invoice-bytes "Original product" "20260202"))]
      (is (= 1 (:revised (:summary again))))
      (is (= [] (:errors (:summary again)))))))

(deftest a-superseded-pdf-edited-during-the-sweep-is-kept-and-reported
  (let [settings (sweep-settings)
        attachment (atom (invoice-bytes "Original product" "20260101"))
        mail (mailbox-holding attachment)
        first-path (:local-path (:pending (sweep! mail settings)))
        _ (reset! attachment (invoice-bytes "Corrected product" "20260101"))
        save! store/save-state!
        {:keys [summary]} (with-redefs [store/save-state! (fn [path tempfile state]
                                                            (save! path tempfile state)
                                                            (when (= path (:state-file settings))
                                                              (spit first-path "edited by hand")))]
                            (sweep! mail settings))]
    (is (= "edited by hand" (slurp first-path)))
    (is (= [{:message-id "rfc-1" :reason :changed-local-pdf}] (:errors summary)))))

(deftest a-pending-pdf-changed-on-disk-is-kept-and-reported
  (let [settings (sweep-settings)
        mail (mailbox-holding (atom (invoice-bytes "Original product" "20260101")))
        first-path (:local-path (:pending (sweep! mail settings)))
        _ (spit first-path "edited by hand")
        {:keys [summary pending]} (sweep! mail settings)]
    (is (not= first-path (:local-path pending)))
    (is (= "edited by hand" (slurp first-path)))
    (is (= [{:message-id "rfc-1" :reason :changed-local-pdf}] (:errors summary)))))

(deftest a-duplicate-download-that-cannot-be-removed-does-not-stop-the-sweep
  (let [settings (sweep-settings)
        mail (mailbox-holding (atom (invoice-bytes "Original product" "20260101")))
        first-run (sweep! mail settings)
        read-text pdf/read-pdf-text!
        locked-folders (atom [])
        again (with-redefs [pdf/read-pdf-text! (fn [path]
                                                 (let [folder (.getParentFile (io/file path))]
                                                   (swap! locked-folders conj folder)
                                                   (.setWritable folder false)
                                                   (read-text path)))]
                (sweep! mail settings))]
    (run! #(.setWritable ^java.io.File % true) @locked-folders)
    (is (seq @locked-folders))
    (is (= (:pending first-run) (:pending again)))
    (is (= [] (:errors (:summary again))))))

(deftest a-failed-search-never-prints-the-configured-names
  (let [settings (assoc-in (sweep-settings) [:mail :search-terms] ["Private Clinic Name"])
        mail (scripted-mail/mail-provider
              {:search (fn [_terms _token] (throw (ex-info "provider unavailable" {})))})
        {:keys [summary output]} (sweep! mail settings)]
    (is (not (str/includes? output "Private Clinic Name")))
    (is (= [1 2 3 4] (mapv :query-number (:errors summary))))))

(deftest a-sweep-with-nothing-to-search-is-refused
  (testing "blank terms and no queries would otherwise report a healthy empty sweep"
    (let [settings (assoc (sweep-settings) :mail {:queries [] :search-terms ["" " "]})]
      (is (= :no-search-queries
             (try (sweep! (mailbox-holding (atom nil)) settings)
                  (catch clojure.lang.ExceptionInfo failure (:reason (ex-data failure)))))))))
