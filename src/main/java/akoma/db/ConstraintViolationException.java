package akoma.db;

/** The database refused the change: a duplicate, a missing parent, a protected row or a rule. */
public class ConstraintViolationException extends DataAccessException {
    private static final long serialVersionUID = 1L;

    public ConstraintViolationException(String message, Throwable cause) {
        super(message, cause);
    }
}
