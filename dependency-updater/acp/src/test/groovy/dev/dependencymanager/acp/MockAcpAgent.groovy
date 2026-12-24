package dev.dependencymanager.acp

import groovy.json.JsonOutput
import groovy.json.JsonSlurper

/** Independent, deterministic stdio peer. No real coding agent or network is needed. */
class MockAcpAgent {
    static void main(String[] args) {
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, 'UTF-8'))
        PrintWriter output = new PrintWriter(new OutputStreamWriter(System.out, 'UTF-8'), true)
        JsonSlurper parser = new JsonSlurper()
        Map pendingPrompt = null

        String line
        while ((line = input.readLine()) != null) {
            Map message = parser.parseText(line) as Map
            switch (message.method) {
                case 'initialize':
                    assert message.params.protocolVersion == 1
                    assert message.params.clientCapabilities?.terminal != true
                    assert message.params.clientCapabilities?.fs?.writeTextFile != true
                    send(output, [id: message.id, result: [protocolVersion: 1, agentCapabilities: [:], authMethods: []]])
                    break
                case 'session/new':
                    assert new File(message.params.cwd as String).isAbsolute()
                    assert message.params.mcpServers == []
                    send(output, [id: message.id, result: [sessionId: 'mock-session']])
                    break
                case 'session/prompt':
                    assert message.params.sessionId == 'mock-session'
                    String prompt = message.params.prompt[0].text
                    if (prompt == 'timeout') {
                        // Intentionally wait for cancellation or EOF.
                        break
                    }
                    if (prompt == 'permission') {
                        pendingPrompt = message
                        send(output, [id: 'permission-1', method: 'session/request_permission',
                            params: [sessionId: 'mock-session', toolCall: [toolCallId: 'tool-1'],
                                options: [[optionId: 'allow', name: 'Allow', kind: 'allow_once'],
                                          [optionId: 'deny', name: 'Reject', kind: 'reject_once']]]])
                        break
                    }
                    chunk(output, 'mock-session', 'agent_thought_chunk', 'not part of answer')
                    chunk(output, 'mock-session', 'agent_message_chunk', 'hello ')
                    chunk(output, 'mock-session', 'agent_message_chunk', 'world')
                    send(output, [id: message.id, result: [stopReason: prompt == 'refuse' ? 'refusal' : 'end_turn']])
                    break
                case 'session/cancel':
                case '$/cancel_request':
                    break
                default:
                    if (message.id == 'permission-1' && pendingPrompt != null) {
                        assert message.result.outcome.outcome == 'selected'
                        assert message.result.outcome.optionId == 'deny'
                        chunk(output, 'mock-session', 'agent_message_chunk', 'permission denied')
                        send(output, [id: pendingPrompt.id, result: [stopReason: 'end_turn']])
                        pendingPrompt = null
                    } else if (message.method && message.containsKey('id')) {
                        send(output, [id: message.id, error: [code: -32601, message: 'Method not found']])
                    }
            }
        }
    }

    private static void chunk(PrintWriter output, String sessionId, String kind, String text) {
        send(output, [method: 'session/update',
                      params: [sessionId: sessionId, update: [sessionUpdate: kind, content: [type: 'text', text: text]]]])
    }

    private static void send(PrintWriter output, Map message) {
        output.println(JsonOutput.toJson([jsonrpc: '2.0'] + message))
    }
}
