(ns groundwork-node.files
  "The compressed copies a release wrote beside a built file (file.br, file.gz:
   groundwork-browser-build), chosen for a request as groundwork-bridge's JVM server
   chooses them."
  (:require ["node:fs" :as fs]
            [clojure.string :as str]))

;; RFC 9110, 12.5.3: Accept-Encoding = #( codings [ weight ] ), weight = OWS ";" OWS "q=" qvalue
(def ^:private accepted-coding-pattern
  #"(?i)([!#$%&'*+.^_`|~0-9a-z-]+)(?:[ \t]*;[ \t]*q=(0(?:\.[0-9]{0,3})?|1(?:\.0{0,3})?))?")

(defn read-accepted-codings
  "Accept-Encoding's codings in the header's order, [[coding quality] …], the coding in
   lowercase, the quality 1 when unsaid; an element that isn't a coding with an optional q
   is left out."
  [header]
  (into []
        (keep (fn [element]
                (when-let [[_ coding quality] (re-matches accepted-coding-pattern (str/trim element))]
                  [(str/lower-case coding) (if quality (js/parseFloat quality) 1)])))
        (str/split (or header "") #",")))

(defn- takes?
  "Whether the codings take one of names: listed with a quality above 0, else * is; the
   first listing of each counts."
  [codings names]
  (let [first-of (fn [names] (some (fn [[coding quality]] (when (contains? names coding) quality)) codings))
        quality  (or (first-of names) (first-of #{"*"}))]
    (boolean (and quality (pos? quality)))))

(def ^:private copies
  "The copies a file may have beside it, the smallest first."
  [{:coding "br" :names #{"br"} :extension ".br"}
   {:coding "gzip" :names #{"gzip" "x-gzip"} :extension ".gz"}])

(defn- is-file? [path]
  (js/Promise. (fn [done _] (fs/stat path (fn [e ^js st] (done (boolean (and (not e) (.isFile st)))))))))

(defn choose-compressed-copy
  "A promise of the copy of file (its path) a request with the Accept-Encoding header gets,
   {:file path :coding \"br\"}, :file nil when it takes none that is there; :varies? whether
   any copy is there, so the answer depends on the header."
  [file accept-encoding]
  (let [codings (read-accepted-codings accept-encoding)]
    (.then (js/Promise.all (into-array (map #(is-file? (str file (:extension %))) copies)))
           (fn [there]
             (let [present (keep-indexed (fn [i copy] (when (aget there i) copy)) copies)
                   {:keys [coding extension]} (some #(when (takes? codings (:names %)) %) present)]
               {:file    (when extension (str file extension))
                :coding  coding
                :varies? (boolean (seq present))})))))
