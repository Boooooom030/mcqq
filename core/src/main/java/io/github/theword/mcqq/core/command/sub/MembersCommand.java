package io.github.theword.mcqq.core.command.sub;

import io.github.theword.mcqq.core.Bridge;
import io.github.theword.mcqq.core.command.SubCommand;
import java.util.List;

public final class MembersCommand extends SubCommand {
    private final Bridge bridge;

    public MembersCommand(Bridge bridge) {
        this.bridge = bridge;
    }

    @Override
    public String name() {
        return "members";
    }

    @Override
    public String description() {
        return "列出 MC 里可以用 @名字/@QQ号/@openid 提到的 QQ 成员及其 OpenID（游戏内点击可复制）";
    }

    @Override
    public List<String> execute(List<String> args) {
        return this.bridge.memberLines();
    }
}
