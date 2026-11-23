package br.ufrn.imd.imdtravel;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Repository
public class SalesRepository {

    @Value("${sales.file-path:/data/sales.jsonl}")
    private String salesFilePath;

    private final ObjectMapper mapper = new ObjectMapper();
    private Path filePath;

    @PostConstruct
    public synchronized void init() throws IOException {
        this.filePath = Path.of(salesFilePath);
        if (filePath.getParent() != null) {
            Files.createDirectories(filePath.getParent());
        }
        if (!Files.exists(filePath)) {
            Files.createFile(filePath);
        }
    }

    public synchronized void appendSale(Map<String, Object> record) throws IOException {
        String line = mapper.writeValueAsString(record) + System.lineSeparator();
        Files.writeString(filePath, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public synchronized List<Map<String, Object>> findAll() throws IOException {
        List<Map<String, Object>> result = new ArrayList<>();
        if (!Files.exists(filePath)) {
            return result;
        }
        for (String line : Files.readAllLines(filePath)) {
            if (!line.isBlank()) {
                result.add(mapper.readValue(line, new TypeReference<>() {}));
            }
        }
        return result;
    }

    public synchronized boolean isStorageWritable() {
        return filePath != null && Files.exists(filePath) && Files.isWritable(filePath);
    }
}