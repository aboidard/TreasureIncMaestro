package org.bogomips.treasureInc;

import io.quarkus.test.common.http.TestHTTPEndpoint;
import io.quarkus.test.hibernate.reactive.panache.TransactionalUniAsserter;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.vertx.RunOnVertxContext;
import jakarta.ws.rs.core.Response;
import org.bogomips.treasureInc.maestro.user.User;
import org.bogomips.treasureInc.maestro.user.UserResource;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.sql.Timestamp;

import static io.restassured.RestAssured.given;
import static org.hamcrest.CoreMatchers.*;

@QuarkusTest
@TestHTTPEndpoint(UserResource.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class UserRessourceTest {

    public static String API_KEY_TEST = "TESTAPIKEY";
    public static String API_KEY_TEST_HEADER = "X-API-KEY";

    public static String publicKey = "TESTUSERRES";
    public static String createdAt;

    @Test
    @Order(1)
    @RunOnVertxContext
    public void initUser(TransactionalUniAsserter asserter) {
        // players are created by the engine only: insert one directly
        asserter.execute(() -> {
            User u = new User(publicKey, "AbCdEfGhIjKlMnOpQrStUvWxYz0123", 100);
            u.createdAt = new Timestamp(System.currentTimeMillis());
            u.updatedAt = u.createdAt;
            return u.persist();
        });
    }

    @Test
    @Order(2)
    public void shouldNotCreateUser() {
        given()
                .header(API_KEY_TEST_HEADER, API_KEY_TEST)
                .contentType("application/json")
                .when().post()
                .then()
                .statusCode(Response.Status.METHOD_NOT_ALLOWED.getStatusCode());
    }

    @Test
    @Order(3)
    public void shouldUpdateUserByPublicKey() {
        createdAt = given()
                .header(API_KEY_TEST_HEADER, API_KEY_TEST)
                .contentType("application/json")
                .body("{\"money\": 200}")
                .put(publicKey)
                .then()
                .statusCode(Response.Status.OK.getStatusCode())
                .body("publicKey", is(publicKey))
                .body("privateKey", is(nullValue()))
                .body("privateKeyHash", is(nullValue()))
                .body("money", is(200))
                .body("createdAt", notNullValue())
                .body("updatedAt", notNullValue())
                .extract().path("createdAt");
    }

    @Test
    @Order(4)
    public void shouldFindUserByPublicKey() {
        given()
                .header(API_KEY_TEST_HEADER, API_KEY_TEST)
                .contentType("application/json")
                .get(publicKey)
                .then()
                .statusCode(Response.Status.OK.getStatusCode())
                .body("publicKey", is(publicKey))
                .body("privateKey", is(nullValue()))
                .body("privateKeyHash", is(nullValue()))
                .body("money", is(200))
                .body("createdAt", is(createdAt))
                .body("updatedAt", notNullValue());
    }
}
