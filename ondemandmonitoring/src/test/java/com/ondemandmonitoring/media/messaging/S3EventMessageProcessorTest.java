package com.ondemandmonitoring.media.messaging;

import static org.mockito.Mockito.*;

import tools.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.media.service.IMediaValidationService;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;

class S3EventMessageProcessorTest {
    private final IMediaValidationService validation = mock(IMediaValidationService.class);
    private final S3EventMessageProcessor processor = new S3EventMessageProcessor(new ObjectMapper(), validation);

    @Test
    void acknowledgesMixedMessageOnlyAfterEveryUploadIsResolved() throws Exception {
        var sqs = mock(SqsClient.class);
        var consumer = new SqsMediaEventConsumer(sqs, processor);
        var message = Message.builder().receiptHandle("receipt").body("""
                {"Records":[
                  {"eventName":"ObjectCreated:Put","s3":{"bucket":{"name":"dev"},
                   "object":{"key":"staging/missions/new","sequencer":"A"}}},
                  {"eventName":"ObjectCreated:Put","s3":{"bucket":{"name":"dev"},
                   "object":{"key":"staging/missions/known","sequencer":"B"}}}
                ]}
                """).build();
        when(validation.processObjectCreated("dev", "staging/missions/new", "A"))
                .thenReturn(IMediaValidationService.Outcome.UNMATCHED_UPLOAD, IMediaValidationService.Outcome.HANDLED);
        when(validation.processObjectCreated("dev", "staging/missions/known", "B"))
                .thenReturn(IMediaValidationService.Outcome.HANDLED);

        consumer.handle(message);
        verify(validation).processObjectCreated("dev", "staging/missions/known", "B");
        verifyNoInteractions(sqs);

        consumer.handle(message);
        verify(sqs).deleteMessage(DeleteMessageRequest.builder().receiptHandle("receipt").build());
    }

    @Test
    void ignoresS3TestEvent() throws Exception {
        processor.process("{\"Service\":\"Amazon S3\",\"Event\":\"s3:TestEvent\"}");
        verifyNoInteractions(validation);
    }

    @Test
    void decodesKeyAndPassesObjectCreatedToValidator() throws Exception {
        processor.process("""
                {"Records":[{"eventName":"ObjectCreated:Put","s3":{"bucket":{"name":"bucket"},
                "object":{"key":"staging%2Fmission%2Fphoto+one.jpg","sequencer":"A12"}}}]}
                """);
        verify(validation).processObjectCreated("bucket", "staging/mission/photo one.jpg", "A12");
    }
}
