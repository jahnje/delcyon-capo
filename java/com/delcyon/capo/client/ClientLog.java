package com.delcyon.capo.client;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

/**
 * The client's warnings and errors, kept until its next request to the server carries them there (ControllerRequest
 * adds them; the server logs each under the client's name). At most the last MAXIMUM_RECORDS are kept; how many were
 * dropped is said with the next ones sent.
 */
public class ClientLog extends Handler
{
    private static final int MAXIMUM_RECORDS = 200;
    /** the longest text one record sends (its stack trace is cut past this) */
    private static final int MAXIMUM_TEXT = 16000;

    /** one record, ready to send */
    public static class Entry
    {
        public final String level;
        public final String time;
        public final String source;
        public final String text;

        Entry(String level, String time, String source, String text)
        {
            this.level = level;
            this.time = time;
            this.source = source;
            this.text = text;
        }
    }

    private final ConcurrentLinkedDeque<Entry> entries = new ConcurrentLinkedDeque<Entry>();
    private final AtomicInteger dropped = new AtomicInteger();

    public ClientLog()
    {
        setLevel(Level.WARNING);
    }

    @Override
    public void publish(LogRecord record)
    {
        if (record == null || isLoggable(record) == false)
        {
            return;
        }
        StringBuilder text = new StringBuilder(record.getMessage() == null ? "" : record.getMessage());
        if (record.getThrown() != null)
        {
            StringWriter trace = new StringWriter();
            record.getThrown().printStackTrace(new PrintWriter(trace));
            text.append('\n').append(trace);
        }
        String sent = text.length() > MAXIMUM_TEXT ? text.substring(0, MAXIMUM_TEXT) + "\n..." : text.toString();
        String source = (record.getSourceClassName() == null ? "" : record.getSourceClassName().substring(record.getSourceClassName().lastIndexOf('.') + 1)) + (record.getSourceMethodName() == null ? "" : "." + record.getSourceMethodName());
        entries.addLast(new Entry(record.getLevel().getName(), new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(record.getMillis())), source, sent));
        while (entries.size() > MAXIMUM_RECORDS && entries.pollFirst() != null)
        {
            dropped.incrementAndGet();
        }
    }

    /** what's waiting to go to the server, taken: it's sent once */
    public List<Entry> take()
    {
        List<Entry> taken = new ArrayList<Entry>();
        int lost = dropped.getAndSet(0);
        if (lost > 0)
        {
            taken.add(new Entry("WARNING", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()), "ClientLog", lost + " earlier warnings or errors weren't kept to send (more than " + MAXIMUM_RECORDS + " at once) - see the client's own log"));
        }
        Entry entry;
        while ((entry = entries.pollFirst()) != null)
        {
            taken.add(entry);
        }
        return taken;
    }

    @Override
    public void flush()
    {
    }

    @Override
    public void close()
    {
    }
}
