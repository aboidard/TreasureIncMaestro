# TreasureIncMaestro

Service d'administration et d'exploitation : Java 21, Quarkus (REST Jackson), Hibernate Reactive Panache,
PostgreSQL réactif, Redis, mailer, scheduler, Micrometer/Prometheus. Port 8082 ; `/q/*` sur le port de management 9000.
Son interface web est la page `/admin` de TreasureIncWeb.

## Organisation
- `src/main/java/org/bogomips/treasureInc/maestro/` : `admin` (sync, cadeaux, réglages, évènements, portails,
  status), `user`, `reporting` (rapport hebdo par e-mail), `metrics`, `health`, `security` (`ApiFilter`).
- `src/main/resources/application.yml` : configuration.
- `src/main/docker/Dockerfile` : image (construite par les skills `deploy-local` / `deliver-prod`).
- `README.md` : référence des endpoints. Requêtes Bruno : `treasure-inc-conf/rest/T_INC/maestro`.

## Commandes
```shell
./mvnw test             # tests @QuarkusTest : PostgreSQL et Redis via dev services (Docker requis)
./mvnw quarkus:dev
```
Sans Docker pour Testcontainers : voir la section « Tests » du README (conteneurs lancés à la main).

## Règles
- Tous les endpoints REST passent par `ApiFilter` (en-tête `X-API-KEY`) ; ne jamais en exposer un sans.
- Maestro lit Redis sans y écrire, et n'écrit pas la logique de jeu : ce qui modifie l'état des joueurs
  (sync, cadeaux, réglages…) est une requête envoyée au moteur sur `message-log`.
- Ne jamais lire ni renvoyer `users.private_key` (`User.privateKeyHash` reste `@JsonIgnore`).
- Une jauge Prometheus ne doit pas interroger Redis/PostgreSQL : elle lit le dernier résumé calculé.
- Version : `pom.xml` et `application.yml` (voir `AGENTS.md` à la racine).
