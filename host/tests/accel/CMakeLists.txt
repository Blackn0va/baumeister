# Tests des Moduls accel: Auswahl des Rechenwegs (rein, aus kraken/tests/accel übernommen). Das Laden der Kerne
# selbst ist unverändert aus kraken und dort getestet.
swbh_add_test(swbh_test_accel SOURCES test_choose.cpp LIBS swbh::accel)
