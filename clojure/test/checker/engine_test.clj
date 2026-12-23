(ns checker.engine-test
  (:require [clojure.test :refer [deftest is testing]]
            [checker.engine :as engine]
            [checker.rules :as rules]))

(def ^:private base-compiled-rules
  {:classes nil
   :rules
   [{:code     "empty-text"
     :scope    "record"
     :severity "error"
     :pred     #(zero? (count (get % "text")))
     :render   (constantly "Текст пуст")}
    {:code     "duplicate"
     :scope    "exact-group"
     :severity "error"
     :pred     #(= 1 (get % "distinct_labels"))
     :render   (constantly "Одинаковые тексты и метки")}
    {:code     "label-conflict"
     :scope    "exact-group"
     :severity "warning"
     :pred     #(> (get % "distinct_labels") 1)
     :render   (constantly "Одинаковый текст, разные метки")}]})

(def ^:private base-sample-request
  {"records"
   [{"id" 1 "text" "Доставка вовремя" "label" "positive"}
    {"id" 2 "text" "Курьер приехал"   "label" "positive"}
    {"id" 3 "text" "Курьер приехал"   "label" "positive"}
    {"id" 4 "text" "Ждал неделю"      "label" "negative"}
    {"id" 5 "text" "Ждал неделю"      "label" "positive"}
    {"id" 6 "text" ""                 "label" "negative"}
    {"id" 7 "text" "Всё хорошо"       "label" "positve"}]
   "exact_groups"
   [{"row_ids" [2 3] "count" 2 "distinct_labels" 1 "distinct_texts" 1}
    {"row_ids" [4 5] "count" 2 "distinct_labels" 2 "distinct_texts" 1}]})

(deftest evaluate-base-control-example-test
  (let [result (engine/evaluate base-compiled-rules base-sample-request)]
    (is (nil? (get result "classes")))
    (is (= [{"code"     "empty-text"
             "severity" "error"
             "scope"    "record"
             "row_ids"  [6]
             "message"  "Текст пуст"}
            {"code"     "duplicate"
             "severity" "error"
             "scope"    "exact-group"
             "row_ids"  [2 3]
             "message"  "Одинаковые тексты и метки"}
            {"code"     "label-conflict"
             "severity" "warning"
             "scope"    "exact-group"
             "row_ids"  [4 5]
             "message"  "Одинаковый текст, разные метки"}]
           (get result "issues")))
    (is (= {"total" 7
            "label_counts" {"positive" 4 "negative" 2 "positve" 1}
            "issue_counts" {"empty-text" 1 "duplicate" 1 "label-conflict" 1}}
           (get result "stats")))))

(deftest evaluate-clean-and-empty-datasets-test
  (testing "Чистый набор данных без замечаний"
    (let [req {"records" [{"id" 1 "text" "Хорошо" "label" "positive"}
                          {"id" 2 "text" "Плохо"  "label" "negative"}]
               "exact_groups" []}
          res (engine/evaluate base-compiled-rules req)]
      (is (= [] (get res "issues")))
      (is (= {"total" 2
              "label_counts" {"positive" 1 "negative" 1}
              "issue_counts" {}}
             (get res "stats")))))

  (testing "Пустой набор данных (только заголовок)"
    (let [res (engine/evaluate base-compiled-rules {"records" [] "exact_groups" []})]
      (is (= [] (get res "issues")))
      (is (= {"total" 0 "label_counts" {} "issue_counts" {}}
             (get res "stats")))))

  (testing "Отсутствующие или nil поля в запросе обрабатываются безопасно"
    (let [res (engine/evaluate {:classes nil :rules []} {"records" nil})]
      (is (= [] (get res "issues")))
      (is (= {"total" 0 "label_counts" {} "issue_counts" {}}
             (get res "stats"))))))

(deftest multiple-rules-same-code-and-context-rendering-test
  (let [ruleset {:classes ["positive" "negative"]
                 :rules
                 [{:code     "empty-text"
                   :scope    "record"
                   :severity "error"
                   :pred     #(empty? (get % "text"))
                   :render   (constantly "Текст пуст")}
                  {:code     "invalid-label"
                   :scope    "record"
                   :severity "warning"
                   :pred     #(= "" (get % "label"))
                   :render   (constantly "Метка пуста")}
                  {:code     "invalid-label"
                   :scope    "record"
                   :severity "warning"
                   :pred     #(let [lbl (get % "label")]
                                (and (not= "" lbl)
                                     (not (#{"positive" "negative"} lbl))))
                   :render   #(str "Метка «" (get % "label") "» вне списка классов")}
                  {:code     "duplicate"
                   :scope    "exact-group"
                   :severity "error"
                   :pred     #(and (= 1 (get % "distinct_labels"))
                                   (>= (get % "count") 2)
                                   (= 1 (get % "distinct_texts")))
                   :render   #(str "Повторов: " (get % "count"))}]}
        req {"records" [{"id" 1 "text" ""      "label" ""}
                        {"id" 2 "text" "Текст" "label" "typo"}
                        {"id" 3 "text" "Текст" "label" "typo"}]
             "exact_groups" [{"row_ids" [2 3]
                              "count" 2
                              "distinct_labels" 1
                              "distinct_texts" 1}]}
        res (engine/evaluate ruleset req)]
    (is (= ["positive" "negative"] (get res "classes")))
    (is (= [{"code" "empty-text" "severity" "error" "scope" "record"
             "row_ids" [1] "message" "Текст пуст"}
            {"code" "invalid-label" "severity" "warning" "scope" "record"
             "row_ids" [1] "message" "Метка пуста"}
            {"code" "invalid-label" "severity" "warning" "scope" "record"
             "row_ids" [2] "message" "Метка «typo» вне списка классов"}
            {"code" "invalid-label" "severity" "warning" "scope" "record"
             "row_ids" [3] "message" "Метка «typo» вне списка классов"}
            {"code" "duplicate" "severity" "error" "scope" "exact-group"
             "row_ids" [2 3] "message" "Повторов: 2"}]
           (get res "issues")))
    (is (= {"total" 3
            "label_counts" {"" 1 "typo" 2}
            "issue_counts" {"empty-text" 1 "invalid-label" 3 "duplicate" 1}}
           (get res "stats")))))

(def ^:private extended-ruleset-raw
  {"classes" ["positive" "negative"]
   "params"  {"min_length" 3 "max_length" 1000 "min_class_share" 25}
   "rules"
   [{"code" "empty-text" "scope" "record" "severity" "error"
     "when" ["=" ["length" "text"] 0]
     "message" "Текст пуст"}
    {"code" "invalid-label" "scope" "record" "severity" "warning"
     "when" ["=" "label" ["quote" ""]]
     "message" "Метка пуста"}
    {"code" "invalid-label" "scope" "record" "severity" "warning"
     "when" ["and" ["!=" "label" ["quote" ""]] ["not" ["in" "label" "classes"]]]
     "message" "Метка «{label}» вне списка классов"}
    {"code" "too-short" "scope" "record" "severity" "error"
     "when" ["and" [">" ["length" "text"] 0] ["<" ["length" "text"] "min_length"]]
     "message" "Текст короче {min_length} символов"}
    {"code" "too-long" "scope" "record" "severity" "warning"
     "when" [">" ["length" "text"] "max_length"]
     "message" "Текст длиннее {max_length} символов"}
    {"code" "noise-pattern" "scope" "record" "severity" "error"
     "when" ["or"
             ["matches" "text" ["quote" "<[^>]+>"]]
             ["matches" "text" ["quote" "https?://|www\\."]]
             ["matches" "text" ["quote" "^[\\p{P}\\s]+$"]]]
     "message" "В тексте HTML-теги или ссылки, либо только пунктуация"}
    {"code" "duplicate" "scope" "exact-group" "severity" "error"
     "when" ["=" "distinct_labels" 1]
     "message" "Одинаковые тексты и метки"}
    {"code" "label-conflict" "scope" "exact-group" "severity" "warning"
     "when" [">" "distinct_labels" 1]
     "message" "Одинаковый текст, разные метки"}
    {"code" "near-duplicate" "scope" "fuzzy-group" "severity" "error"
     "when" ["and" ["=" "distinct_labels" 1] [">" "distinct_texts" 1]]
     "message" "Тексты совпадают без учёта регистра, пунктуации и символов"}
    {"code" "near-label-conflict" "scope" "fuzzy-group" "severity" "warning"
     "when" ["and" [">" "distinct_labels" 1] [">" "distinct_texts" 1]]
     "message" "Похожие тексты, разные метки"}
    {"code" "class-imbalance" "scope" "dataset" "severity" "warning"
     "when" ["<" "class_share" "min_class_share"]
     "message" "Доля класса {class}: {class_share}%"}]})

(deftest evaluate-extended-control-example-test
  (let [compiled (rules/compile-ruleset (rules/validate-ruleset extended-ruleset-raw))
        req      {"records"
                  [{"id" 1  "text" "Доставка вовремя"           "label" "positive"}
                   {"id" 2  "text" "Курьер приехал"             "label" "positive"}
                   {"id" 3  "text" "Курьер приехал"             "label" "positive"}
                   {"id" 4  "text" "Ждал неделю"                "label" "negative"}
                   {"id" 5  "text" "Ждал неделю"                "label" "positive"}
                   {"id" 6  "text" ""                           "label" "negative"}
                   {"id" 7  "text" "Всё хорошо"                 "label" "positve"}
                   {"id" 8  "text" "Ок"                         "label" "positive"}
                   {"id" 9  "text" "<b>Отлично!</b> https://"   "label" "positive"}
                   {"id" 10 "text" "курьер приехал!"            "label" "positive"}]
                  "exact_groups"
                  [{"row_ids" [2 3] "count" 2 "distinct_labels" 1 "distinct_texts" 1}
                   {"row_ids" [4 5] "count" 2 "distinct_labels" 2 "distinct_texts" 1}]
                  "fuzzy_groups"
                  [{"row_ids" [2 3 10] "count" 3 "distinct_labels" 1 "distinct_texts" 2}
                   {"row_ids" [4 5]    "count" 2 "distinct_labels" 2 "distinct_texts" 1}]}
        res      (engine/evaluate compiled req)]
    (is (= ["positive" "negative"] (get res "classes")))
    (is (= [{"code" "empty-text" "severity" "error" "scope" "record"
             "row_ids" [6] "message" "Текст пуст"}
            {"code" "invalid-label" "severity" "warning" "scope" "record"
             "row_ids" [7] "message" "Метка «positve» вне списка классов"}
            {"code" "too-short" "severity" "error" "scope" "record"
             "row_ids" [8] "message" "Текст короче 3 символов"}
            {"code" "noise-pattern" "severity" "error" "scope" "record"
             "row_ids" [9] "message" "В тексте HTML-теги или ссылки, либо только пунктуация"}
            {"code" "duplicate" "severity" "error" "scope" "exact-group"
             "row_ids" [2 3] "message" "Одинаковые тексты и метки"}
            {"code" "label-conflict" "severity" "warning" "scope" "exact-group"
             "row_ids" [4 5] "message" "Одинаковый текст, разные метки"}
            {"code" "near-duplicate" "severity" "error" "scope" "fuzzy-group"
             "row_ids" [2 3 10] "message" "Тексты совпадают без учёта регистра, пунктуации и символов"}
            {"code" "class-imbalance" "severity" "warning" "scope" "dataset"
             "class" "negative" "row_ids" [] "message" "Доля класса negative: 22,2%"}]
           (get res "issues")))
    (is (= {"total" 10
            "label_counts" {"positive" 7 "negative" 2 "positve" 1}
            "issue_counts" {"empty-text" 1 "invalid-label" 1 "too-short" 1
                            "noise-pattern" 1 "duplicate" 1 "label-conflict" 1
                            "near-duplicate" 1 "class-imbalance" 1}}
           (get res "stats")))))

(deftest evaluate-fuzzy-conflict-and-class-imbalance-edge-cases-test
  (let [compiled (rules/compile-ruleset
                  (rules/validate-ruleset
                   {"classes" ["positive" "negative" "neutral"]
                    "params"  {"min_class_share" 25}
                    "rules"
                    [{"code" "near-label-conflict" "scope" "fuzzy-group" "severity" "warning"
                      "when" ["and" [">" "distinct_labels" 1] [">" "distinct_texts" 1]]
                      "message" "Похожие тексты, разные метки"}
                     {"code" "class-imbalance" "scope" "dataset" "severity" "warning"
                      "when" ["<" "class_share" "min_class_share"]
                      "message" "Доля класса {class}: {class_share}%"}]}))]
    (testing "Нечёткий конфликт меток и допустимый класс без единой записи (0,0%)"
      (let [req {"records"      [{"id" 1 "text" "Отлично"  "label" "positive"}
                                 {"id" 2 "text" "отлично!" "label" "negative"}
                                 {"id" 3 "text" "Нормально" "label" "positive"}
                                 {"id" 4 "text" "Хорошо"   "label" "positive"}]
                 "fuzzy_groups" [{"row_ids" [1 2] "count" 2 "distinct_labels" 2 "distinct_texts" 2}]}
            res (engine/evaluate compiled req)]
        ;; positive = 75%, negative = 25% (ровно на пороге -> нет замечания), neutral = 0% -> замечание
        (is (= [{"code" "near-label-conflict" "severity" "warning" "scope" "fuzzy-group"
                 "row_ids" [1 2] "message" "Похожие тексты, разные метки"}
                {"code" "class-imbalance" "severity" "warning" "scope" "dataset"
                 "class" "neutral" "row_ids" [] "message" "Доля класса neutral: 0,0%"}]
               (get res "issues")))))

    (testing "База 0 (нет записей с допустимой меткой) -> замечания о балансе не выдаются"
      (let [req {"records" [{"id" 1 "text" "А" "label" ""}
                            {"id" 2 "text" "Б" "label" "unknown"}]}
            res (engine/evaluate compiled req)]
        (is (= [] (get res "issues")))
        (is (= {"total" 2 "label_counts" {"" 1 "unknown" 1} "issue_counts" {}}
               (get res "stats")))))))
