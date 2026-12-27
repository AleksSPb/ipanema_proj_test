package ru.booking.identity;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public class UserRepository {
    private final JdbcTemplate jdbc;

    public UserRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public UUID upsertByPhone(String phone) {
        return jdbc.queryForObject("INSERT INTO app_user(phone) VALUES (?) ON CONFLICT(phone) DO UPDATE SET phone=excluded.phone RETURNING id",
                UUID.class, phone);
    }

    public Optional<User> findById(UUID id) {
        return jdbc.query("SELECT id,phone,name FROM app_user WHERE id=?",
                (rs, row) -> new User(rs.getObject("id", UUID.class), rs.getString("phone"), rs.getString("name")), id)
                .stream().findFirst();
    }

    public void updateName(UUID id, String name) {
        jdbc.update("UPDATE app_user SET name=? WHERE id=?", name, id);
    }
}
