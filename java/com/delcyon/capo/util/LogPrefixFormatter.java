package com.delcyon.capo.util;

import java.util.logging.Formatter;
import java.util.logging.LogRecord;

/**
 * One line per message: prefix, time, level, where from and the message ("CLIENT: 2026-12-16 13:30:00 INFO
 * CapoClient.run: ..."), then any exception's stack trace.
 */
public class LogPrefixFormatter extends Formatter
{

    private String prefix;

    public LogPrefixFormatter(String prefix)
    {
        this.prefix = prefix;
    }
    
    @Override
    public String format(LogRecord record)
    {
        String source = record.getSourceClassName() == null ? record.getLoggerName() : record.getSourceClassName().substring(record.getSourceClassName().lastIndexOf('.') + 1) + (record.getSourceMethodName() == null ? "" : "." + record.getSourceMethodName());
        StringBuilder line = new StringBuilder(prefix);
        line.append(String.format("%1$tF %1$tT %2$s %3$s: %4$s%n", record.getMillis(), record.getLevel().getName(), source, formatMessage(record)));
        if (record.getThrown() != null)
        {
            java.io.StringWriter stackTrace = new java.io.StringWriter();
            record.getThrown().printStackTrace(new java.io.PrintWriter(stackTrace));
            line.append(stackTrace);
        }
        return line.toString();
    }

}
