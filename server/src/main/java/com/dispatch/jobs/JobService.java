package com.dispatch.jobs;

import org.springframework.stereotype.Service;
import java.util.Optional;

@Service
public class JobService {
    private final JobStore store;

    public JobService(JobStore store) {
        this.store = store;
    }

    public Submission submit(SubmitJob request) {
        return store.submit(request);
    }

    public Optional<JobDetail> find(long id) {
        return store.find(id);
    }

    public JobPage list(JobState state, int page, int size) {
        return store.list(state, page, size);
    }
}
