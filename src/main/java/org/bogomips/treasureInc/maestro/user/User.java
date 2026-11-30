package org.bogomips.treasureInc.maestro.user;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.quarkus.hibernate.reactive.panache.PanacheEntityBase;
import io.smallrye.mutiny.Uni;
import jakarta.persistence.*;

import java.security.SecureRandom;
import java.sql.Timestamp;

@Entity
@Table(name = "users")
public class User extends PanacheEntityBase {
    public static String  CHARACTERS_PRIVATE_KEY = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    public static String  CHARACTERS_PUBLIC_KEY = "0123456789";
    public static int DEFAULT_MONEY = 100000;
    public static int PRIVATE_KEY_LENGTH = 30;
    public static int PUBLIC_KEY_LENGTH = 11;
    // the keys are credentials: SecureRandom, as in the engine
    private static final SecureRandom RANDOM = new SecureRandom();

    @Id
    @SequenceGenerator(name = "users_id_seq", sequenceName = "users_id_seq", allocationSize = 1)
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "users_id_seq")
    public Integer id;

    @Column(name = "public_key")
    public String publicKey;

    /**
     * Not the private key: its salted hash ({@link PrivateKeyHash}), the only form stored. Never read nor written
     * through the REST API.
     */
    @Column(name = "private_key")
    @JsonIgnore
    public String privateKeyHash;

    public Integer money;

    // The premium currency, owned by the engine: read only here, the column defaults to 0 on insert.
    @Column(insertable = false, updatable = false)
    public Integer gems;

    public Timestamp createdAt;

    public Timestamp updatedAt;
    public Timestamp lastLogin;

    public User() {
    }

    /** A user whose private key is {@code privateKey}: only its salted hash is kept. */
    @SuppressWarnings("unused")
    public User(String publicKey, String privateKey, Integer money) {
        this.publicKey = publicKey;
        this.privateKeyHash = PrivateKeyHash.hash(privateKey);
        this.money = money;
    }

    public static Uni<User> findByPublicKey(String publicKey) {
        return find("publicKey", publicKey).firstResult();
    }

    public static Uni<Long> countByLastLoginGreaterThan(Timestamp lastLogin) {
        return find("lastLogin > ?1", lastLogin).count();
    }

    public static Uni<Long> countByCreatedAtGreaterThan(Timestamp timestamp) {
        return find("createdAt > ?1", timestamp).count();
    }

    public static Uni<Long> countByCreatedAtGreaterThanOrEqual(Timestamp timestamp) {
        return find("createdAt >= ?1", timestamp).count();
    }

    public static String generatePrivateKey() {
        return randomKey(CHARACTERS_PRIVATE_KEY, PRIVATE_KEY_LENGTH);
    }

    public static String generatePublicKey() {
        return randomKey(CHARACTERS_PUBLIC_KEY, PUBLIC_KEY_LENGTH);
    }

    private static String randomKey(String characters, int length) {
        StringBuilder sb = new StringBuilder(length);
        RANDOM.ints(length, 0, characters.length()).forEach(i -> sb.append(characters.charAt(i)));
        return sb.toString();
    }
}
