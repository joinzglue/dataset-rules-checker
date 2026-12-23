(ns checker.core-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [checker.core :as core])
  (:import [clojure.lang ExceptionInfo]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- make-temp-dir []
  (.toFile (Files/createTempDirectory "checker-core-test" (into-array FileAttribute []))))

(defn- delete-tree! [^java.io.File f]
  (when (.isDirectory f)
    (doseq [child (.listFiles f)]
      (delete-tree! child)))
  (.delete f))

(defn- write-utf8! [file text]
  (with-open [w (io/writer file :encoding "UTF-8")]
    (.write w ^String text)))

(defn- read-utf8 [file]
  (with-open [r (io/reader file :encoding "UTF-8")]
    (slurp r)))

(deftest process-files-base-rules-test
  (let [dir (make-temp-dir)]
    (try
      (let [req-file  (io/file dir "request.json")
            resp-file (io/file dir "out" "response.json")
            req-data  {"rules_path"   "../rules/base.json"
                       "records"      [{"id" 1 "text" "Доставка вовремя" "label" "positive"}
                                       {"id" 2 "text" "Курьер приехал"   "label" "positive"}
                                       {"id" 3 "text" "Курьер приехал"   "label" "positive"}
                                       {"id" 4 "text" "Ждал неделю"      "label" "negative"}
                                       {"id" 5 "text" "Ждал неделю"      "label" "positive"}
                                       {"id" 6 "text" ""                 "label" "negative"}
                                       {"id" 7 "text" "Всё хорошо"       "label" "positve"}]
                       "exact_groups" [{"row_ids" [2 3] "count" 2 "distinct_labels" 1 "distinct_texts" 1}
                                       {"row_ids" [4 5] "count" 2 "distinct_labels" 2 "distinct_texts" 1}]
                       "fuzzy_groups" []}]
        (write-utf8! req-file (json/write-str req-data :escape-unicode false :escape-slash false))
        (core/process-files (.getPath req-file) (.getPath resp-file))
        (let [raw-text (read-utf8 resp-file)
              parsed   (json/read-str raw-text)]
          (testing "Ответ записан чистым UTF-8 без \\uXXXX"
            (is (str/includes? raw-text "Текст пуст"))
            (is (not (str/includes? raw-text "\\u"))))
          (testing "Структура ответа совпадает с контрактом базовой версии"
            (is (contains? parsed "classes"))
            (is (nil? (get parsed "classes")))
            (is (= 3 (count (get parsed "issues"))))
            (is (= {"total" 7
                    "label_counts" {"positive" 4 "negative" 2 "positve" 1}
                    "issue_counts" {"empty-text" 1 "duplicate" 1 "label-conflict" 1}}
                   (get parsed "stats"))))))
      (finally
        (delete-tree! dir)))))

(deftest process-files-errors-test
  (let [dir (make-temp-dir)]
    (try
      (testing "Отсутствующий файл запроса"
        (let [ex (try
                   (core/process-files (.getPath (io/file dir "missing.json"))
                                       (.getPath (io/file dir "resp.json")))
                   nil
                   (catch ExceptionInfo e e))]
          (is (= :request-error (:type (ex-data ex))))))

      (testing "Битый JSON запроса"
        (let [bad-req (io/file dir "bad.json")]
          (write-utf8! bad-req "{broken")
          (let [ex (try
                     (core/process-files (.getPath bad-req)
                                         (.getPath (io/file dir "resp.json")))
                     nil
                     (catch ExceptionInfo e e))]
            (is (= :request-error (:type (ex-data ex)))))))

      (testing "Отсутствует rules_path в запросе"
        (let [no-rules (io/file dir "no_rules.json")]
          (write-utf8! no-rules "{\"records\": []}")
          (let [ex (try
                     (core/process-files (.getPath no-rules)
                                         (.getPath (io/file dir "resp.json")))
                     nil
                     (catch ExceptionInfo e e))]
            (is (= :request-error (:type (ex-data ex)))))))

      (testing "Некорректный файл правил пробрасывает :rules-error"
        (let [bad-rules (io/file dir "bad_rules.json")
              req-file  (io/file dir "req_bad_rules.json")]
          (write-utf8! bad-rules "{\"rules\": [{\"code\": \"duplicate\", \"scope\": \"exact-group\", \"severity\": \"warning\", \"when\": true, \"message\": \"x\"}]}")
          (write-utf8! req-file (json/write-str {"rules_path" (.getPath bad-rules) "records" []}))
          (let [ex (try
                     (core/process-files (.getPath req-file)
                                         (.getPath (io/file dir "resp.json")))
                     nil
                     (catch ExceptionInfo e e))]
            (is (= :rules-error (:type (ex-data ex)))))))
      (finally
        (delete-tree! dir)))))
