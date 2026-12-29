package onetap.sender;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;

/** What the two web pages say when something is wrong. */
@ControllerAdvice(assignableTypes = {DemoPage.class, OutagePage.class})
public class PageErrors {

    @ExceptionHandler({ResourceAccessException.class, HttpServerErrorException.class, ResponseStatusException.class})
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    @ResponseBody
    public String notRunning() {
        return "The posting service is not answering. If you stopped it on the outage page, wait half a minute. "
                + "If not, start it. Then load this page again.";
    }

    @ExceptionHandler({HttpClientErrorException.NotFound.class, HttpClientErrorException.BadRequest.class})
    @ResponseStatus(HttpStatus.NOT_FOUND)
    @ResponseBody
    public String notFound() {
        return "That visit does not exist, or the posting service was started without the demo profile.";
    }
}
