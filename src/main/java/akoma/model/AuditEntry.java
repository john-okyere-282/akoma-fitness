package akoma.model;

/** One line of the audit log: which table and row changed, how, and who did it. */
public record AuditEntry(String tableName, String rowKey, String action, String changedBy) {
}
