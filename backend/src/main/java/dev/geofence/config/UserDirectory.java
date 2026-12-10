package dev.geofence.config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Users come from a file mounted at deploy time (USERS_FILE); it is a secret, so it is never
 * in the image or the repository. Passwords are hashed with BCrypt on load and the plain text is
 * not kept. Every instance loads the same file, so either instance can check a login.
 */
@Component
public class UserDirectory {

    public enum Role { INGEST, OPERATOR, SUPERVISOR }

    public record User(String username, Role role, String passwordHash) {}

    private static final Logger log = LoggerFactory.getLogger(UserDirectory.class);
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(10);
    private final Map<String, User> users;
    private final String dummyHash;

    public UserDirectory(@Value("${geofence.users-file}") Path file, ObjectMapper mapper) throws IOException {
        if (!Files.isReadable(file)) {
            throw new IllegalStateException("Users file is not readable: " + file + " (set USERS_FILE)");
        }
        List<Map<String, String>> raw = mapper.readValue(file.toFile(), new TypeReference<>() {});
        Map<String, User> loaded = new HashMap<>();
        for (Map<String, String> u : raw) {
            String name = u.get("username");
            String password = u.get("password");
            String role = u.get("role");
            if (name == null || name.isBlank() || password == null || password.isEmpty() || role == null) {
                throw new IllegalStateException("Users file entry needs username, password and role");
            }
            if (loaded.put(name, new User(name, Role.valueOf(role), encoder.encode(password))) != null) {
                throw new IllegalStateException("Duplicate username in users file: " + name);
            }
        }
        this.users = Map.copyOf(loaded);
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
        log.info("Loaded {} users", users.size());   // count only: no names, no passwords
    }

    /** Returns the user when the password matches. Takes the same time for unknown users. */
    public Optional<User> authenticate(String username, String password) {
        User user = username == null ? null : users.get(username);
        boolean ok = encoder.matches(password == null ? "" : password, user == null ? dummyHash : user.passwordHash());
        return ok && user != null ? Optional.of(user) : Optional.empty();
    }
}
