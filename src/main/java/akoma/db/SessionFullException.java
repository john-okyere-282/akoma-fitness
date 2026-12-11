package akoma.db;

/** The class is at capacity. Raised from the database's capacity trigger, not from Java logic. */
public class SessionFullException extends ConstraintViolationException {
    private static final long serialVersionUID = 1L;

    public SessionFullException(String message, Throwable cause) {
        super(message, cause);
    }
}
