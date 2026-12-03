package br.ufrn.imd.imdtravel;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Outbox Pattern em disco (pending-bonuses.tsv) para bônus pendentes.
 * Garante consistência eventual quando o serviço Fidelity sofre crash.
 */
@Component
public class BonusOutbox {

    public record PendingBonus(String cid, String transactionId, String user, int bonus, String createdAt) {}

    private final Path outboxFile;
    private final ConcurrentLinkedQueue<PendingBonus> queue = new ConcurrentLinkedQueue<>();
    private final AtomicLong totalQueued = new AtomicLong(0);
    private final AtomicLong totalRecovered = new AtomicLong(0);
    private final Object fileLock = new Object();

    public BonusOutbox(@Value("${SALES_DIR:/data}") String salesDir) {
        this.outboxFile = Path.of(salesDir, "pending-bonuses.tsv");
    }

    // Recarrega pendências do disco caso o próprio IMDTravel seja reiniciado
    @PostConstruct
    public void loadExisting() {
        synchronized (fileLock) {
            if (!Files.exists(outboxFile)) {
                return;
            }
            try {
                for (String line : Files.readAllLines(outboxFile, StandardCharsets.UTF_8)) {
                    if (line.isBlank()) {
                        continue;
                    }
                    String[] parts = line.split("\t", 5);
                    if (parts.length == 5) {
                        queue.add(new PendingBonus(
                                parts[0],
                                parts[1],
                                parts[2],
                                Integer.parseInt(parts[3]),
                                parts[4]
                        ));
                    }
                }
            } catch (IOException ignored) {
            }
        }
    }

    // Enfileira em memória e persiste no arquivo TSV para reenvio assíncrono
    public void enqueue(String cid, String transactionId, String user, int bonus) {
        PendingBonus item = new PendingBonus(
                sanitize(cid),
                sanitize(transactionId),
                sanitize(user),
                bonus,
                Instant.now().toString()
        );
        synchronized (fileLock) {
            queue.add(item);
            totalQueued.incrementAndGet();
            try {
                Files.createDirectories(outboxFile.getParent());
                Files.writeString(
                        outboxFile,
                        formatLine(item) + System.lineSeparator(),
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND
                );
            } catch (IOException ignored) {
            }
        }
    }

    public List<PendingBonus> snapshot() {
        return List.copyOf(queue);
    }

    // Remove o item da fila e atualiza o arquivo após confirmação de entrega no Fidelity
    public void markDelivered(PendingBonus item) {
        synchronized (fileLock) {
            if (queue.remove(item)) {
                totalRecovered.incrementAndGet();
                rewriteFileLocked();
            }
        }
    }

    private void rewriteFileLocked() {
        try {
            Files.createDirectories(outboxFile.getParent());
            List<String> lines = new ArrayList<>();
            for (PendingBonus item : queue) {
                lines.add(formatLine(item));
            }
            Files.write(
                    outboxFile,
                    lines,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING
            );
        } catch (IOException ignored) {
        }
    }

    private String formatLine(PendingBonus item) {
        return item.cid() + "\t" + item.transactionId() + "\t" + item.user() + "\t" + item.bonus() + "\t" + item.createdAt();
    }

    private String sanitize(String value) {
        return value == null ? "" : value.replace("\t", " ").replace("\n", " ").replace("\r", " ");
    }

    public Map<String, Object> status() {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("pendingCount", queue.size());
        info.put("totalQueued", totalQueued.get());
        info.put("totalRecovered", totalRecovered.get());
        return info;
    }
}