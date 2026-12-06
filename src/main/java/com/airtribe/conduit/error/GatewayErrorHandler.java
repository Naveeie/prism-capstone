package com.airtribe.conduit.error;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// Turns every rejection into the same body shape the API contract documents:
//   {"error": {"message": "...", "type": "...", "code": "..."}}
// Controllers throw GatewayException. This class writes the response, so no controller builds bodies by hand.
@RestControllerAdvice
public class GatewayErrorHandler {

    public record ErrorResponse(ErrorDetail error) {
    }

    public record ErrorDetail(String message, String type, String code) {
    }

    @ExceptionHandler(GatewayException.class)
    public ResponseEntity<ErrorResponse> handle(GatewayException e) {
        return ResponseEntity.status(e.status()).body(body(e.getMessage(), e.type()));
    }

    // The request body was not valid JSON or did not match the expected shape.
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(body("The request body is not valid JSON for this endpoint", "invalid_request_error"));
    }

    // The code repeats the type, which is the reason, so clients can branch on either field.
    private static ErrorResponse body(String message, String type) {
        return new ErrorResponse(new ErrorDetail(message, type, type));
    }
}
