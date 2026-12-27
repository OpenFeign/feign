/*
 * Copyright © 2012 The Feign Authors (feign@commonhaus.dev)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package feign.form.feign.spring;

import static feign.form.ContentType.MULTIPART;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Arrays.asList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.DEFINED_PORT;

import feign.Feign;
import feign.RequestTemplate;
import feign.Response;
import feign.form.MultipartFormContentProcessor;
import feign.form.multipart.Output;
import feign.form.spring.SpringFormEncoder;
import feign.form.spring.SpringSingleMultipartFileWriter;
import feign.jackson.JacksonEncoder;
import feign.spring.SpringContract;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.web.multipart.MultipartFile;

@SpringBootTest(
    webEnvironment = DEFINED_PORT,
    classes = Server.class,
    properties = "server.port=8080")
@DirtiesContext(classMode = ClassMode.AFTER_CLASS)
class SpringFormEncoderTest {

  private final Client client =
      Feign.builder()
          .contract(new SpringContract())
          .encoder(new SpringFormEncoder(new JacksonEncoder()))
          .target(Client.class, "http://localhost:8080");

  @Test
  void upload1Test() throws Exception {
    var folder = "test_folder";
    var file = new MockMultipartFile("file", "test".getBytes(UTF_8));
    var message = "message test";

    assertThat(client.upload1(folder, file, message))
        .isEqualTo(new String(file.getBytes()) + ':' + message + ':' + folder);
  }

  @Test
  void upload2Test() throws Exception {
    var folder = "test_folder";
    var file = new MockMultipartFile("file", "test".getBytes(UTF_8));
    var message = "message test";

    assertThat(client.upload2(file, folder, message))
        .isEqualTo(new String(file.getBytes()) + ':' + message + ':' + folder);
  }

  @Test
  void uploadFileNameAndContentTypeTest() throws Exception {
    var folder = "test_folder";
    var file =
        new MockMultipartFile(
            "file", "hello.dat", "application/octet-stream", "test".getBytes(UTF_8));
    var message = "message test";

    assertThat(client.upload3(file, folder, message))
        .isEqualTo(file.getOriginalFilename() + ':' + file.getContentType() + ':' + folder);
  }

  @Test
  void upload4Test() throws Exception {
    var map = new HashMap<Object, Object>();
    map.put("one", 1);
    map.put("two", 2);

    var userName = "popa";
    var id = "42";

    assertThat(client.upload4(id, map, userName)).isEqualTo(userName + ':' + id + ':' + map.size());
  }

  @Test
  void upload5Test() throws Exception {
    var file = new MockMultipartFile("popa.txt", "Hello world".getBytes(UTF_8));
    var dto = new Dto("field 1 value", 42, file);

    assertThat(client.upload5(dto)).isNotNull().extracting(Response::status).isEqualTo(200);
  }

  @Test
  void upload6ArrayTest() throws Exception {
    var file1 = new MockMultipartFile("popa1", "popa1", null, "Hello".getBytes(UTF_8));
    var file2 = new MockMultipartFile("popa2", "popa2", null, " world".getBytes(UTF_8));

    assertThat(client.upload6Array(new MultipartFile[] {file1, file2})).isEqualTo("Hello world");
  }

  @Test
  void upload6CollectionTest() throws Exception {
    List<MultipartFile> list =
        asList(
            (MultipartFile) new MockMultipartFile("popa1", "popa1", null, "Hello".getBytes(UTF_8)),
            (MultipartFile)
                new MockMultipartFile("popa2", "popa2", null, " world".getBytes(UTF_8)));

    assertThat(client.upload6Collection(list)).isEqualTo("Hello world");
  }

  @Test
  void upload7ArrayWithSameNameTest() throws Exception {
    assertThat(client.upload7Array(filesWithSameName().toArray(new MultipartFile[0])))
        .isEqualTo("a.txt=first;b.txt=second;c.txt=third;other");
  }

  @Test
  void upload7CollectionWithSameNameTest() throws Exception {
    assertThat(client.upload7Collection(filesWithSameName()))
        .isEqualTo("a.txt=first;b.txt=second;c.txt=third;other");
  }

  @Test
  void customWriterStillReceivesFilesWithUniqueName() {
    var encoder = new SpringFormEncoder();
    var processor = (MultipartFormContentProcessor) encoder.getContentProcessor(MULTIPART);
    var written = new ArrayList<String>();
    processor.addFirstWriter(
        new SpringSingleMultipartFileWriter() {
          @Override
          protected void write(Output output, String key, Object value) {
            written.add(key);
          }
        });
    var template = new RequestTemplate().header("Content-Type", "multipart/form-data");

    encoder.encode(
        new MultipartFile[] {
          new MockMultipartFile("one", new byte[0]), new MockMultipartFile("two", new byte[0])
        },
        MultipartFile[].class,
        template);

    assertThat(written).containsExactlyInAnyOrder("one", "two");
  }

  private static List<MultipartFile> filesWithSameName() {
    return List.of(
        new MockMultipartFile("files", "a.txt", null, "first".getBytes(UTF_8)),
        new MockMultipartFile("other", "d.txt", null, "other".getBytes(UTF_8)),
        new MockMultipartFile("files", "b.txt", null, "second".getBytes(UTF_8)),
        new MockMultipartFile("files", "c.txt", null, "third".getBytes(UTF_8)));
  }
}
