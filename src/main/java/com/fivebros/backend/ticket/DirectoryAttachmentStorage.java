package com.fivebros.backend.ticket;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;

/** Lưu trong một thư mục của máy đang chạy; dùng cho máy dev và test. */
class DirectoryAttachmentStorage implements AttachmentStorage {
    private final Path directory;

    DirectoryAttachmentStorage(String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    @Override
    public void save(String key, byte[] content, MediaType type) throws IOException {
        Files.createDirectories(directory);
        Files.write(directory.resolve(key), content, StandardOpenOption.CREATE_NEW);
    }

    @Override
    public Resource load(String key) {
        Resource file = new FileSystemResource(directory.resolve(key));
        return file.isReadable() ? file : null;
    }

    @Override
    public void delete(String key) throws IOException {
        Files.deleteIfExists(directory.resolve(key));
    }
}
