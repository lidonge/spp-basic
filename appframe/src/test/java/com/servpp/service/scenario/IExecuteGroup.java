package com.servpp.service.scenario;

import com.servpp.service.Service;

/** Test support (NGR S2): the old hand-written group API, rebuilt over the generated-block runtime. */
public interface IExecuteGroup extends IExecutor {
    @Override
    default Service getService() {
        return null;
    }
    IExecutor[] getServices();
}
