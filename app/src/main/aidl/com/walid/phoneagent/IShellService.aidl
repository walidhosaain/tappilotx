package com.walid.phoneagent;

interface IShellService {
    String exec(String script) = 1;
    void destroy() = 16777114;
}
