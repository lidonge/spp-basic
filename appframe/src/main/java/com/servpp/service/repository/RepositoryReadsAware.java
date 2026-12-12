package com.servpp.service.repository;

/** A generated service whose body runs its own repository reads (NGR S3); the application hands it the reads. */
public interface RepositoryReadsAware {
    void configureRepositoryReads(RepositoryReads reads);

    RepositoryReads repositoryReads();
}
