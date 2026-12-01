package com.cloud_idaas.core.exception;

public class ServerException extends RuntimeException {
    private static final long serialVersionUID = 2501055020735740747L;

    private int statusCode;

    /** HTTP response status, or zero when no response status is available. */
    public int getStatusCode() {
        return statusCode;
    }

    public ServerException(int statusCode, String errorCode, String message, String requestId) {
        this(errorCode, message, requestId);
        this.statusCode = statusCode;
    }

    private String errorCode;
    private String errorMessage;
    private String requestId;

    public ServerException() {
    }

    public ServerException(String errorCode, String message){
        super(message);
        this.errorCode = errorCode;
        this.errorMessage = message;
    }

    public ServerException(String errorCode, String message, String requestId) {
        super(message);
        this.errorCode = errorCode;
        this.errorMessage = message;
        this.requestId = requestId;
    }

    public ServerException(Throwable cause) {
        super(cause);
    }

    public ServerException(String message, Throwable cause) {
        super(message, cause);
        this.errorMessage = message;
    }

    public ServerException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
        this.errorMessage = message;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public void setErrorCode(String errorCode) {
        this.errorCode = errorCode;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }
}
