package org.bogomips.treasureInc.maestro.user;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.quarkus.hibernate.reactive.panache.PanacheEntityBase;
import io.smallrye.mutiny.Uni;
import jakarta.persistence.*;

import java.sql.Timestamp;
import java.util.Collection;

@Entity
@Table(name = "users")
public class User extends PanacheEntityBase {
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

    /** Users who logged in since {@code timestamp} or whose public key is in {@code publicKeys}, each counted once. */
    public static Uni<Long> countLoggedInSinceOrAmong(Timestamp timestamp, Collection<String> publicKeys) {
        return publicKeys.isEmpty()
                ? count("lastLogin >= ?1", timestamp)
                : count("lastLogin >= ?1 or publicKey in ?2", timestamp, publicKeys);
    }
}
