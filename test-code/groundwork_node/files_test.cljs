(ns groundwork-node.files-test
  "The compressed copy a request gets: the smallest it takes of those that are there."
  (:require ["node:fs" :as fs]
            ["node:os" :as os]
            ["node:path" :as path]
            [cljs.test :refer [async deftest is testing]]
            [groundwork-node.api :as node]
            [groundwork-node.files :as files]))

(defn- make-file [& extensions]
  (let [file (path/join (fs/mkdtempSync (path/join (os/tmpdir) "groundwork-node-files-")) "main.js")]
    (doseq [extension (cons "" extensions)] (fs/writeFileSync (str file extension) "x"))
    file))

(deftest accept-encoding-is-read-by-its-grammar
  (is (= [["br" 1] ["gzip" 0.5] ["*" 0]] (files/read-accepted-codings "BR, gzip;q=0.5 , *;q=0")))
  (is (= [["gzip" 1]] (files/read-accepted-codings "br;q=2, ,gzip")) "a quality above 1 is no coding")
  (is (= [] (files/read-accepted-codings nil) (files/read-accepted-codings ""))))

(deftest the-smallest-copy-the-browser-takes
  (async done
    (let [both (make-file ".br" ".gz") gz (make-file ".gz") bare (make-file)
          cases [[both "gzip, deflate, br, zstd" ".br" "br" true "Brotli first"]
                 [both "gzip" ".gz" "gzip" true "no Brotli asked"]
                 [both "br;q=0, gzip" ".gz" "gzip" true "Brotli refused"]
                 [both "*" ".br" "br" true "anything"]
                 [both nil nil nil true "no header: the file itself, and still it varies"]
                 [gz "br" nil nil true "the copy it takes isn't there"]
                 [gz "br, gzip" ".gz" "gzip" true "the one that is"]
                 [bare "br, gzip" nil nil false "no copies"]]]
      (-> (js/Promise.all (into-array (map (fn [[file header]] (node/choose-compressed-copy file header)) cases)))
          (.then (fn [chosen]
                   (testing "each request"
                     (doseq [[[file header extension coding varies? why] got] (map vector cases chosen)]
                       (is (= {:file (when extension (str file extension)) :coding coding :varies? varies?} got)
                           (str why ": " (pr-str header)))))))
          (.finally done)))))
