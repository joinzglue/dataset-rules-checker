(ns checker.rules-test
  (:require [clojure.test :refer [deftest is testing]]
            [checker.rules :as rules])
  (:import [clojure.lang ExceptionInfo]))

(defn- assert-rules-error [pattern f]
  (let [ex (try
             (f)
             nil
             (catch ExceptionInfo e e))]
    (is (some? ex) (str "Ожидалась ошибка правил, подходящая под: " pattern))
    (when ex
      (is (= :rules-error (:type (ex-data ex))))
      (is (re-find pattern (ex-message ex))
          (str "Сообщение '" (ex-message ex) "' не соответствует шаблону " pattern)))))

(def ^:private extended-ruleset-raw
  {"classes" ["positive" "negative"]
   "params"  {"min_length" 3
              "max_length" 1000
              "min_class_share" 25}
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

(deftest load-base-rules-file-test
  (let [loaded (rules/load-rules-file "../rules/base.json")]
    (is (nil? (:classes loaded)))
    (is (= {} (:params loaded)))
    (is (= ["empty-text" "duplicate" "label-conflict"]
           (mapv :code (:rules loaded))))))

(deftest validate-extended-ruleset-test
  (let [loaded (rules/validate-ruleset extended-ruleset-raw)]
    (is (= ["positive" "negative"] (:classes loaded)))
    (is (= {"min_length" 3 "max_length" 1000 "min_class_share" 25} (:params loaded)))
    (is (= 11 (count (:rules loaded))))))

(deftest parse-json-with-bom-and-invalid-json-test
  (testing "UTF-8 BOM в начале JSON-строки допускается"
    (let [json-str "\uFEFF{\"rules\": []}"]
      (is (= {:classes nil :params {} :rules []}
             (rules/parse-rules-json json-str)))))

  (testing "Битый JSON отклоняется"
    (assert-rules-error #"синтаксис JSON" #(rules/parse-rules-json "{broken")))

  (testing "Несуществующий файл отклоняется"
    (assert-rules-error #"Не удалось прочитать" #(rules/load-rules-file "no_such_rules.json"))))

(deftest root-structure-errors-test
  (assert-rules-error #"объектом JSON" #(rules/validate-ruleset []))
  (assert-rules-error #"Неизвестный ключ верхнего уровня" #(rules/validate-ruleset {"rules" [] "extra" 1}))
  (assert-rules-error #"отсутствует обязательный раздел 'rules'" #(rules/validate-ruleset {}))
  (assert-rules-error #"списком правил" #(rules/validate-ruleset {"rules" {}})))

(deftest classes-and-params-validation-test
  (testing "Некорректный раздел classes"
    (assert-rules-error #"непустым списком" #(rules/validate-ruleset {"classes" [] "rules" []}))
    (assert-rules-error #"непустым списком" #(rules/validate-ruleset {"classes" nil "rules" []}))
    (assert-rules-error #"непустой строкой" #(rules/validate-ruleset {"classes" [""] "rules" []}))
    (assert-rules-error #"непустой строкой" #(rules/validate-ruleset {"classes" [123] "rules" []}))
    (assert-rules-error #"повторяющихся названий" #(rules/validate-ruleset {"classes" ["a" "a"] "rules" []})))

  (testing "Некорректный раздел params и конфликт с именами полей"
    (assert-rules-error #"объектом JSON" #(rules/validate-ruleset {"params" [] "rules" []}))
    (assert-rules-error #"неподдерживаемый тип" #(rules/validate-ruleset {"params" {"x" nil} "rules" []}))
    (assert-rules-error #"неподдерживаемый тип" #(rules/validate-ruleset {"params" {"x" {"nested" 1}} "rules" []}))
    (doseq [reserved ["text" "label" "count" "distinct_labels" "distinct_texts"
                      "class" "class_share" "class_count" "classes"]]
      (assert-rules-error #"совпадает со встроенным именем поля"
                          #(rules/validate-ruleset {"params" {reserved 1} "rules" []})))))

(deftest rule-keys-scope-and-severity-test
  (let [base-rule {"code" "custom" "scope" "record" "severity" "warning"
                   "when" true "message" "ok"}]
    (testing "Отсутствующие и лишние ключи"
      (doseq [k ["code" "scope" "severity" "when" "message"]]
        (assert-rules-error #"отсутствует обязательный ключ"
                            #(rules/validate-ruleset {"rules" [(dissoc base-rule k)]})))
      (assert-rules-error #"неизвестный ключ"
                          #(rules/validate-ruleset {"rules" [(assoc base-rule "extra" 1)]})))

    (testing "Некорректные code, scope, severity"
      (assert-rules-error #"непустой строкой"
                          #(rules/validate-ruleset {"rules" [(assoc base-rule "code" "  ")]}))
      (assert-rules-error #"неизвестная область проверки"
                          #(rules/validate-ruleset {"rules" [(assoc base-rule "scope" "unknown")]}))
      (assert-rules-error #"неизвестный уровень важности"
                          #(rules/validate-ruleset {"rules" [(assoc base-rule "severity" "info")]})))))

(deftest fixed-vs-configurable-severities-test
  (testing "Настраиваемые коды принимают и error, и warning"
    (doseq [code ["too-short" "too-long" "noise-pattern"]
            sev  ["error" "warning"]]
      (let [res (rules/validate-ruleset
                 {"rules" [{"code" code "scope" "record" "severity" sev
                            "when" true "message" "ok"}]})]
        (is (= sev (-> res :rules first :severity))))))

  (testing "Фиксированные стандартные коды отклоняют смену уровня важности"
    (doseq [[code scope wrong-sev] [["empty-text"          "record"      "warning"]
                                    ["invalid-label"       "record"      "error"]
                                    ["duplicate"           "exact-group" "warning"]
                                    ["label-conflict"      "exact-group" "error"]
                                    ["near-duplicate"      "fuzzy-group" "warning"]
                                    ["near-label-conflict" "fuzzy-group" "error"]
                                    ["class-imbalance"     "dataset"     "error"]]]
      (assert-rules-error #"уровень важности закреплён"
                          #(rules/validate-ruleset
                            {"classes" ["positive"]
                             "rules" [{"code" code "scope" scope "severity" wrong-sev
                                       "when" true "message" "ok"}]})))))

(deftest classes-requirement-errors-test
  (testing "Использование имени classes без раздела classes"
    (assert-rules-error #"список классов не задан"
                        #(rules/validate-ruleset
                          {"rules" [{"code" "c1" "scope" "record" "severity" "warning"
                                     "when" ["in" "label" "classes"]
                                     "message" "bad"}]})))

  (testing "Правило области dataset без раздела classes"
    (assert-rules-error #"требует указать раздел 'classes'"
                        #(rules/validate-ruleset
                          {"rules" [{"code" "class-imbalance" "scope" "dataset" "severity" "warning"
                                     "when" ["<" "class_share" 25]
                                     "message" "bad"}]}))))

(deftest expression-validation-errors-test
  (let [check-record (fn [expr]
                       (rules/validate-ruleset
                        {"classes" ["positive"]
                         "params" {"min_len" 3 "tags" ["a" "b"]}
                         "rules" [{"code" "t" "scope" "record" "severity" "warning"
                                   "when" expr "message" "msg"}]}))]

    (testing "Неизвестная операция, пустое выражение, нестроковое имя операции"
      (assert-rules-error #"пустое выражение" #(check-record []))
      (assert-rules-error #"имя операции должно быть строкой" #(check-record [123 "text"]))
      (assert-rules-error #"неизвестная операция" #(check-record ["contains" "text" ["quote" "a"]])))

    (testing "Ошибки числа аргументов"
      (assert-rules-error #"требует ровно 1 аргумент" #(check-record ["not"]))
      (assert-rules-error #"требует ровно 1 аргумент" #(check-record ["not" true false]))
      (assert-rules-error #"требует ровно 2 аргумента" #(check-record ["=" 1]))
      (assert-rules-error #"требует ровно 2 аргумента" #(check-record ["=" 1 2 3]))
      (assert-rules-error #"требует не менее 2 аргументов" #(check-record ["and" true]))
      (assert-rules-error #"требует не менее 2 аргументов" #(check-record ["or" false]))
      (assert-rules-error #"требует ровно 1 аргумент" #(check-record ["quote" "a" "b"])))

    (testing "Неизвестные имена и поля из чужой области проверки"
      (assert-rules-error #"неизвестное имя 'unknown'" #(check-record ["=" "unknown" 1]))
      (assert-rules-error #"неизвестное имя 'count'" #(check-record [">" "count" 1]))
      (assert-rules-error #"неизвестное имя 'class_share'" #(check-record ["<" "class_share" 10])))

    (testing "Несовместимые типы"
      (assert-rules-error #"принимает только числа" #(check-record ["<" "text" 3]))
      (assert-rules-error #"аргументы одного типа" #(check-record ["=" "text" 3]))
      (assert-rules-error #"принимает строку и список" #(check-record ["in" "label" "text"]))
      (assert-rules-error #"принимает строку и список" #(check-record ["in" 1 "classes"]))
      (assert-rules-error #"принимает строку" #(check-record ["length" 123]))
      (assert-rules-error #"логические значения" #(check-record ["and" true 1]))
      (assert-rules-error #"логическое значение" #(check-record ["not" "text"]))
      (assert-rules-error #"должно возвращать логическое значение" #(check-record ["length" "text"])))

    (testing "Ошибки matches и регулярных выражений"
      (assert-rules-error #"должен быть строкой" #(check-record ["matches" 5 ["quote" "a"]]))
      (assert-rules-error #"строкой в quote" #(check-record ["matches" "text" "label"]))
      (assert-rules-error #"строкой в quote" #(check-record ["matches" "text" ["quote" ["a"]]]))
      (assert-rules-error #"некорректное регулярное выражение" #(check-record ["matches" "text" ["quote" "[unclosed"]])))))

(deftest message-template-validation-errors-test
  (let [check-msg (fn [msg]
                    (rules/validate-ruleset
                     {"params" {"min_len" 3 "tags" ["a"]}
                      "rules" [{"code" "t" "scope" "record" "severity" "warning"
                                "when" true "message" msg}]}))]
    (is (some? (check-msg "Метка {label}, минимум {min_len}")))
    (assert-rules-error #"должно быть строкой" #(check-msg 42))
    (assert-rules-error #"незакрытая '\{'" #(check-msg "Текст {label"))
    (assert-rules-error #"лишняя закрывающая '\}'" #(check-msg "Текст }"))
    (assert-rules-error #"некорректная подстановка" #(check-msg "Текст {}"))
    (assert-rules-error #"некорректная подстановка" #(check-msg "Текст {{label}}"))
    (assert-rules-error #"неизвестное имя '\{class\}'" #(check-msg "Класс {class}"))
    (assert-rules-error #"нельзя подставлять" #(check-msg "Теги {tags}"))))
