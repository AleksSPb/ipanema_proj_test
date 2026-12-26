package ru.booking;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

public record ApiProblem(String type, String title, int status, String detail) {
    public static ApiProblem of(HttpStatusCode status, String detail) {
        HttpStatus knownStatus = HttpStatus.resolve(status.value());
        String title = knownStatus == null ? "Ошибка запроса" : knownStatus.getReasonPhrase();
        return new ApiProblem("about:blank", title, status.value(), detail);
    }
}
